#!/bin/sh
# 不靠 Gradle 出 APK：aapt2 → javac → d8 → zipalign → apksigner。
#
# 为什么不用 ./gradlew：AGP 会从 Google Maven 拉一份 linux-x86_64 的 aapt2，
# 在 arm64 的机器（手机、PRoot 容器、Apple Silicon 的 Linux 虚拟机）上跑不了。
# 这个壳没有一条第三方依赖（不用 AndroidX，资源就几个 xml），直接把五步拼起来
# 反而更快，也能在任何 aarch64 Linux 上复现。
#
#   ANDROID_JAR=/path/android.jar ./scripts/build-apk-local.sh
#
# 需要的：
#   - JDK 17（javac、keytool）
#   - Android SDK：build-tools 的 lib/d8.jar、lib/apksigner.jar，platforms 里的 android.jar
#   - aarch64 的 aapt2 / zipalign：仓库自带 scripts/tools/aarch64/，
#     x86_64 机器上自动改用 $SDK/build-tools/<ver>/ 里那份
#
# versionCode 规则（重要，别再搞错）：versionCode = major*10000 + minor*1000 + patch。
#   1.8.36 -> 18036；1.8.68 -> 18068。
#   历史：1.8.4=184 … 1.8.36=18036 用的是旧的 1xx 规则；1.8.36 起实际用 18xxx 规则。
#   不显式传 VERSION_CODE 时，本脚本按 VERSION_NAME 自动推导；patch>999 直接报错。
#   不要修改已发布历史 tag 的 versionCode。
#
# 内置 bun 变体（BUNDLE_BUN=1）：把 bun 以 STORED 塞进 lib/arm64-v8a/libmagpiebun.so，产物名加 -bun，
#   targetSdk 仍为 28、内核仍走 assets/files 老路（不动 W^X 相关）。**用户硬规则：没说发布内置版，
#   就不需要发布、也不用编译内置版**——内置版是按需构建，平时只出普通包（默认 BUNDLE_BUN=0）。
set -eu

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

SDK="${ANDROID_SDK:-${ANDROID_HOME:-/opt/android-sdk}}"
SDK="${SDK%/}"
BT_VER="${BUILD_TOOLS_VERSION:-}"
OUT_DIR="${OUT_DIR:-$ROOT/dist}"
VERSION_NAME="${VERSION_NAME:-1.0}"
# 发行包名（applicationId，装进手机的标识）与源码/R 包（namespace，代码里 import 的包）分离：
#   - NAMESPACE  = com.magpie.android   （源码目录 + R.java 所在包，别改）
#   - APP_ID     = com.magpie.android.mod（安装标识，可用环境变量覆盖）
# 二者相同时走老路；不同时（如 .mod 变体）生成 R 后拷一份进 NAMESPACE 包再编译。
NAMESPACE="${NAMESPACE:-com.magpie.android}"
APP_ID="${APP_ID:-com.magpie.android.mod}"

die() { echo "错误：$*" >&2; exit 1; }

# --- versionCode 推导（重要）---------------------------------------
# 实测真实规则：1.8.36 的 APK versionCode = 18036 = major*10000 + minor*1000 + patch。
#   历史：1.8.4=184 … 1.8.36=18036（旧的 1xx 规则已废弃）；1.8.36 起实际用 18xxx 规则。
#   不要修改已发布历史 tag 的 versionCode。
# 未显式传 VERSION_CODE 时，一律由 VERSION_NAME 推导；patch>999 直接报错（会与 minor 进位号码冲突）。
if [ -z "${VERSION_CODE:-}" ]; then
    VERSION_CODE="$(printf '%s' "$VERSION_NAME" | awk -F. '
        {
            maj=$1; sub(/^[vV]/, "", maj);
            min=$2;
            pat=$3; if (pat == "") pat = "0";
            if (maj !~ /^[0-9]+$/ || min !~ /^[0-9]+$/ || pat !~ /^[0-9]+$/) { print "ERRPARSE"; exit }
            if (pat + 0 > 999) { print "ERRPATCH"; exit }
            printf "%d", (maj + 0) * 10000 + (min + 0) * 1000 + (pat + 0)
        }')"
    case "$VERSION_CODE" in
        ERRPARSE) die "无法从 VERSION_NAME 推导 versionCode：'$VERSION_NAME'（需 major.minor.patch 纯数字）" ;;
        ERRPATCH) die "VERSION_NAME '$VERSION_NAME' 的 patch 超过 999，无法推导 versionCode" ;;
    esac
    echo "→ versionCode 由 VERSION_NAME 推导：$VERSION_NAME -> $VERSION_CODE"
fi

# --- 工具 -----------------------------------------------------------

arch="$(uname -m)"
AAPT2="${AAPT2:-}"
ZIPALIGN="${ZIPALIGN:-}"
if [ "$arch" = "aarch64" ] || [ "$arch" = "arm64" ]; then
    [ -x "$ROOT/scripts/tools/aarch64/aapt2" ] && AAPT2="$ROOT/scripts/tools/aarch64/aapt2"
    [ -x "$ROOT/scripts/tools/aarch64/zipalign" ] && ZIPALIGN="$ROOT/scripts/tools/aarch64/zipalign"
fi

# build-tools 目录：容器里可能叫 android-15 之类，按有没有 aapt2 认
bt_dir() {
    for d in "$SDK"/build-tools/* "$SDK"/android-*; do
        [ -d "$d" ] || continue
        [ -f "$d/lib/d8.jar" ] && echo "$d" && return 0
    done
    return 1
}

BT="$(bt_dir || true)"
[ -n "$BT" ] || die "找不到 build-tools（要有 lib/d8.jar）。设 ANDROID_SDK 指向 SDK 根目录。"

[ -n "$AAPT2" ] || AAPT2="$BT/aapt2"
[ -n "$ZIPALIGN" ] || ZIPALIGN="$BT/zipalign"
[ -x "$AAPT2" ] || die "找不到可执行的 aapt2（$AAPT2）。arm64 上请保留 scripts/tools/aarch64/aapt2。"
[ -x "$ZIPALIGN" ] || die "找不到可执行的 zipalign（$ZIPALIGN）"

ANDROID_JAR="${ANDROID_JAR:-}"
if [ -z "$ANDROID_JAR" ]; then
    # 需要一份带 resources.arsc 的 android.jar；API 30 那份能被 build-tools 33 的
    # aapt2 读，API 35 那份不行（arsc 版本太新）。
    for f in "$SDK"/platforms/*/android.jar "$SDK"/android-*/android.jar; do
        [ -f "$f" ] || continue
        ANDROID_JAR="$f"
        case "$f" in
            *android-30/*|*android-11/*) break ;;
        esac
    done
fi
[ -f "$ANDROID_JAR" ] || die "找不到 android.jar，设 ANDROID_JAR 指一个带 resources.arsc 的（API ≤ 30 最好）"

LAMBDA_STUBS="$BT/core-lambda-stubs.jar"
[ -f "$LAMBDA_STUBS" ] || LAMBDA_STUBS=""

command -v javac >/dev/null 2>&1 || die "找不到 javac（要 JDK 17）"
JAVA="${JAVA:-java}"

echo "aapt2     : $AAPT2"
echo "android.jar: $ANDROID_JAR"
echo "build-tools: $BT"

# --- 二进制 ---------------------------------------------------------
# SKIP_KERNEL=1：打「壳子包」（不含 98MB 内核）。手机上已有内核
# （files/magpie/magpie 存在，ensureBinary 绝不覆盖）时直接覆盖装壳包即可，
# 内核保持不变——日常 UI 迭代用这个，不用每次传 99MB。
# 正式发布不带此变量（合内核整包）。
if [ "${SKIP_KERNEL:-0}" = "1" ]; then
    echo "→ SKIP_KERNEL=1：打壳子包（不含内核），产物名加 -shell 后缀"
    OUT_SUFFIX="-shell"
else
    if [ ! -f app/src/main/assets/bin/magpie.bin ]; then
        echo "assets 里没有二进制，先跑 scripts/build-magpie.sh + scripts/sync-binary.sh" >&2
        echo "（或 SKIP_KERNEL=1 打壳子包）" >&2
        die "缺 app/src/main/assets/bin/magpie.bin"
    fi
    OUT_SUFFIX=""
fi

# BUNDLE_BUN=1：打「内置 bun」版——把 bun 以 STORED 塞进 lib/arm64-v8a/libmagpiebun.so，
# 首次装完即可装插件（不用运行时从 GitHub 下 108M bun，国内常 403）。产物名加 -bun。
# 依赖：bun 官方 android-aarch64 构建（ET_DYN），默认 /tmp/bun-1.4.5，可用 BUN_BIN 指定；
#       也可从设备 /data/data/com.magpie.android/files/magpie/data/cache/bun/1.4.5/magpie-bun 导出。
# 用户硬规则：没说发布内置版，就不需要发布也不用编译内置版——按需构建，平时只出普通包。
BUN_BIN="${BUN_BIN:-/tmp/bun-1.4.5}"
if [ "${BUNDLE_BUN:-0}" = "1" ]; then
    if [ "${SKIP_KERNEL:-0}" = "1" ]; then
        die "BUNDLE_BUN=1 与 SKIP_KERNEL=1 互斥（内置版必须是含内核整包）"
    fi
    if [ ! -f "$BUN_BIN" ]; then
        die "BUNDLE_BUN=1 但找不到 bun：$BUN_BIN（用 BUN_BIN 指定，或从设备 cache/bun/1.4.5/magpie-bun 导出）"
    fi
    export BUN_BIN
    OUT_SUFFIX="-bun"
    echo "→ BUNDLE_BUN=1：内置 bun（$BUN_BIN），产物名加 -bun 后缀"
fi

# BUNDLE_PYTHON=1：打「内置 python」版——把 aarch64 的 python3 解释器以 STORED
# 塞进 lib/arm64-v8a/libmagpiepython.so，让依赖 python 的插件（如 magpie-duckai：
# duck.ai 必须用 curl_cffi 的 Chrome 指纹发请求）能在 Bun 里 spawn 起来。
#
# 为什么必须走 lib/：Android 10+ 的 W^X 禁止 exec App 私有目录里的文件，只有
# nativeLibraryDir 可 exec。标准库（lib/python3.x/site-packages）不需要 exec，
# 放 assets/python/python-arm64.tar.gz，首次启动解到 files/magpie/python，
# 由 PYTHONHOME 指过去。
#
# 依赖：
#   PYTHON_BIN        —— aarch64 Android 可执行的 python3（ET_DYN/ET_EXEC 均可），
#                         默认 /tmp/python3-android
#   PYTHON_STDLIB_TAR —— 解释器+标准库 tar.gz（解出 bin/python3、lib/...），
#                         默认 /tmp/python-stdlib-arm64.tar.gz，没有就只内置解释器
PYTHON_BIN="${PYTHON_BIN:-/tmp/python3-android}"
PYTHON_STDLIB_TAR="${PYTHON_STDLIB_TAR:-/tmp/python-stdlib-arm64.tar.gz}"
if [ "${BUNDLE_PYTHON:-0}" = "1" ]; then
    # 两种打包方式都支持：
    #   只给 PYTHON_STDLIB_TAR（内含 bin/python3 + lib/）—— 推荐，targetSdk 28 允许在
    #     App 私有目录 exec，首启解到 files/magpie/python 就能直接用；
    #   给 PYTHON_BIN（单独的解释器）—— 走 nativeLibraryDir，附带给
    #     lib/arm64-v8a/libmagpiepython.so。
    if [ ! -f "$PYTHON_BIN" ] && [ ! -f "$PYTHON_STDLIB_TAR" ]; then
        die "BUNDLE_PYTHON=1 但既没有 PYTHON_BIN 也没有 PYTHON_STDLIB_TAR。
先跑 scripts/fetch-python-android.sh 生成 /tmp/python-stdlib-arm64.tar.gz"
    fi
    export PYTHON_BIN
    if [ -f "$PYTHON_BIN" ]; then
        export PYTHON_BIN
    fi
    if [ -f "$PYTHON_STDLIB_TAR" ]; then
        export PYTHON_STDLIB_TAR
        echo "→ BUNDLE_PYTHON=1：内置 python（$PYTHON_BIN）+ 标准库（$PYTHON_STDLIB_TAR）"
    else
        echo "→ BUNDLE_PYTHON=1：内置 python（$PYTHON_BIN），没有标准库包（需要系统/自备 stdlib）"
        PYTHON_STDLIB_TAR=""
        export PYTHON_STDLIB_TAR
    fi
    OUT_SUFFIX="${OUT_SUFFIX}-py"
fi

# --- 资源 -----------------------------------------------------------

BUILD="$ROOT/build-local"
rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$OUT_DIR"

# AGP 8 不允许 AndroidManifest 里写 package（用 namespace），但 aapt2 要；
# 构建时复制一份补上，源文件保持干净。
# extractNativeLibs="true" 已经在源 manifest 里了（内置版的 bun 靠它解到
# nativeLibraryDir），这里不要再 sed 插一次，否则属性重复、XML 直接非法。
sed "s|<manifest |<manifest package=\"$APP_ID\" |" \
    app/src/main/AndroidManifest.xml > "$BUILD/AndroidManifest.xml"

# .mod 变体：install id(APP_ID) ≠ 源码包(NAMESPACE)。aapt2 只会按 manifest 的
# package(=APP_ID) 解析相对组件名，会把 .MainActivity 解成 com.magpie.android.mod.MainActivity，
# 但 dex 里类在 com.magpie.android —— 启动直接崩。所以在构建副本里把相对组件名
# (.Foo) 展开成 NAMESPACE.Foo；源 manifest 不动（AGP 发行版用 namespace 解析，天然正确）。
if [ "$NAMESPACE" != "$APP_ID" ]; then
    sed -E \
        -e "s|android:name=\"\.([A-Za-z0-9_][A-Za-z0-9_.]*)\"|android:name=\"$NAMESPACE.\1\"|g" \
        -e "s|android:name=\"\.\"|android:name=\"$NAMESPACE\"|g" \
        "$BUILD/AndroidManifest.xml" > "$BUILD/AndroidManifest.xml.tmp" \
        && mv "$BUILD/AndroidManifest.xml.tmp" "$BUILD/AndroidManifest.xml"
    echo "→ 相对组件名已展开到 $NAMESPACE（install id 仍为 $APP_ID）"
fi

echo "→ aapt2 compile"
"$AAPT2" compile --dir app/src/main/res -o "$BUILD/res.zip"

echo "→ aapt2 link"
"$AAPT2" link -I "$ANDROID_JAR" \
    --manifest "$BUILD/AndroidManifest.xml" \
    -o "$BUILD/base.apk" \
    --java "$BUILD/gen" \
    -R "$BUILD/res.zip" \
    --min-sdk-version 24 \
    --target-sdk-version 28 \
    --version-code "$VERSION_CODE" \
    --version-name "$VERSION_NAME" \
    --auto-add-overlay

# aapt2 按 manifest 的 package（=APP_ID）生成 R.java。若 NAMESPACE 与 APP_ID 不同
# （.mod 变体），源码在 NAMESPACE 包里用无修饰的 R，需要一份 NAMESPACE.R：把生成的
# R.java 拷过去、改写包名（资源 ID 值不变，仅包名不同，运行时查资源用 ID，安全）。
if [ "$NAMESPACE" != "$APP_ID" ]; then
    gen_pkg="$BUILD/gen/$(echo "$APP_ID" | tr '.' '/')"
    ns_pkg="$BUILD/gen/$(echo "$NAMESPACE" | tr '.' '/')"
    mkdir -p "$ns_pkg"
    sed "s/^package $APP_ID;/package $NAMESPACE;/" "$gen_pkg/R.java" > "$ns_pkg/R.java"
    echo "→ R.java 包：$APP_ID → $NAMESPACE（mod 变体，源码在 $NAMESPACE）"
fi

# --- Java -----------------------------------------------------------

echo "→ javac"
BOOTCP="$ANDROID_JAR"
[ -n "$LAMBDA_STUBS" ] && BOOTCP="$ANDROID_JAR:$LAMBDA_STUBS"
# 第三方 jar（Shizuku API）：只在 classpath 里，不打进 bootclasspath
LIBS_CP=""
if [ -d app/libs ]; then
    for j in app/libs/*.jar; do
        [ -f "$j" ] || continue
        LIBS_CP="$LIBS_CP:$j"
    done
fi
javac -nowarn -Xlint:-options -source 8 -target 8 \
    -bootclasspath "$BOOTCP" \
    -classpath "${LIBS_CP#:}" \
    -d "$BUILD/classes" \
    "$BUILD/gen/$(echo "$NAMESPACE" | tr '.' '/')/R.java" \
    app/src/main/java/$(echo "$NAMESPACE" | tr '.' '/')/*.java

echo "→ d8"
# shellcheck disable=SC2046
"$JAVA" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
    --release --min-api 24 --lib "$ANDROID_JAR" \
    --output "$BUILD/dex" \
    $(find "$BUILD/classes" -name '*.class') \
    $(ls app/libs/*.jar 2>/dev/null)

# --- 组装 -----------------------------------------------------------

echo "→ 打包"
python3 - "$BUILD" "$ROOT" <<'PY'
import os, sys, zipfile, shutil

build, root = sys.argv[1], sys.argv[2]
base = os.path.join(build, 'base.apk')
out = os.path.join(build, 'unsigned.apk')
if os.path.exists(out):
    os.remove(out)

with zipfile.ZipFile(base) as zin, zipfile.ZipFile(out, 'w') as zout:
    for info in zin.infolist():
        zi = zipfile.ZipInfo(info.filename, date_time=(2026, 1, 1, 0, 0, 0))
        zi.compress_type = info.compress_type
        zi.external_attr = info.external_attr
        zout.writestr(zi, zin.read(info.filename))
    # 代码
    with open(os.path.join(build, 'dex', 'classes.dex'), 'rb') as f:
        zout.writestr(zipfile.ZipInfo('classes.dex', (2026, 1, 1, 0, 0, 0)), f.read(), zipfile.ZIP_DEFLATED)
    # 随 APK 保留上游 magpie 的 MIT 版权与许可声明。
    with open(os.path.join(root, 'app/src/main/assets/MAGPIE_LICENSE.txt'), 'rb') as f:
        zout.writestr(zipfile.ZipInfo('assets/MAGPIE_LICENSE.txt', (2026, 1, 1, 0, 0, 0)), f.read(), zipfile.ZIP_DEFLATED)
    # 图标许可（Lucide / ISC）—— 再分发时保留版权声明是许可要求
    icons_lic = os.path.join(root, 'app/src/main/assets/ICONS_LICENSE.txt')
    if os.path.exists(icons_lic):
        with open(icons_lic, 'rb') as f:
            zout.writestr(zipfile.ZipInfo('assets/ICONS_LICENSE.txt', (2026, 1, 1, 0, 0, 0)), f.read(), zipfile.ZIP_DEFLATED)
    # 二进制：不压缩，首启是拷贝而不是解压（aaptOptions noCompress "bin" 同义）
    # SKIP_KERNEL=1（壳子包）时不写内核——手机上已装的内核不会被覆盖
    skip_kernel = os.environ.get('SKIP_KERNEL', '0') == '1'
    if skip_kernel:
        print('    （壳子包：不含内核）')
    elif os.path.exists(os.path.join(root, 'app/src/main/assets/bin/magpie.bin')):
        with open(os.path.join(root, 'app/src/main/assets/bin/magpie.bin'), 'rb') as f:
            zout.writestr(zipfile.ZipInfo('assets/bin/magpie.bin', (2026, 1, 1, 0, 0, 0)), f.read(), zipfile.ZIP_STORED)
    else:
        print('    （壳子包：不含内核）')
    # 内置 bun 变体：bun 以 STORED 放进 lib/arm64-v8a/libmagpiebun.so
    # （配合提取 extractNativeLibs=true 安装时解到 nativeLibraryDir，运行期 MAGPIE_BUN 指过去）
    if os.environ.get('BUNDLE_BUN', '0') == '1':
        bun = os.environ.get('BUN_BIN', '')
        if not bun or not os.path.exists(bun):
            raise SystemExit('BUNDLE_BUN=1 但 BUN_BIN 不存在: ' + repr(bun))
        zi = zipfile.ZipInfo('lib/arm64-v8a/libmagpiebun.so', date_time=(2026, 1, 1, 0, 0, 0))
        zi.compress_type = zipfile.ZIP_STORED
        zi.external_attr = 0o644 << 16
        zi.file_size = os.path.getsize(bun)
        with open(bun, 'rb') as f, zout.open(zi, 'w') as dst:
            shutil.copyfileobj(f, dst, 1 << 20)
        print('    lib/arm64-v8a/libmagpiebun.so', os.path.getsize(bun), 'bytes (bundled)')
    # 内置 python 变体：解释器以 STORED 放进 lib/arm64-v8a/libmagpiepython.so
    # （Android 10+ 只有 nativeLibraryDir 可 exec，App 私有目录不行）
    if os.environ.get('BUNDLE_PYTHON', '0') == '1':
        py = os.environ.get('PYTHON_BIN', '')
        if py and os.path.exists(py):
            zi = zipfile.ZipInfo('lib/arm64-v8a/libmagpiepython.so', date_time=(2026, 1, 1, 0, 0, 0))
            zi.compress_type = zipfile.ZIP_STORED
            zi.external_attr = 0o644 << 16
            zi.file_size = os.path.getsize(py)
            with open(py, 'rb') as f, zout.open(zi, 'w') as dst:
                shutil.copyfileobj(f, dst, 1 << 20)
            print('    lib/arm64-v8a/libmagpiepython.so', os.path.getsize(py), 'bytes (bundled)')
        # 标准库：不需要 exec，放 assets，首启解到 files/magpie/python
        stdlib = os.environ.get('PYTHON_STDLIB_TAR', '')
        if stdlib and os.path.exists(stdlib):
            zai = zipfile.ZipInfo('assets/python/python-arm64.tar.gz', date_time=(2026, 1, 1, 0, 0, 0))
            zai.compress_type = zipfile.ZIP_STORED
            zai.external_attr = 0o644 << 16
            zai.file_size = os.path.getsize(stdlib)
            with open(stdlib, 'rb') as f, zout.open(zai, 'w') as dst:
                shutil.copyfileobj(f, dst, 1 << 20)
            print('    assets/python/python-arm64.tar.gz', os.path.getsize(stdlib), 'bytes (bundled)')
        else:
            print('    （没有 PYTHON_STDLIB_TAR：只内置解释器，需要系统/自备标准库）')
print('   ', out, os.path.getsize(out), 'bytes')
PY

echo "→ zipalign"
"$ZIPALIGN" -p -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

# --- 签名 -----------------------------------------------------------

# 签名口令/别名一律优先从环境变量注入：KS_PASS / KEY_ALIAS（KEYSTORE 也可覆盖）。
# 发布时务必显式传真实发布 keystore 与口令：KEYSTORE=... KS_PASS=... KEY_ALIAS=...；
# 未设置时回退到仓库内的调试默认值并打印警告（仅限本地调试，切勿用于对外发布）。
# 注意：密钥轮换不可擅自做（换发布钥会让已发布版本的更新签名不一致、无法覆盖升级）。
KEYSTORE="${KEYSTORE:-$ROOT/scripts/debug.keystore}"
if [ -z "${KS_PASS:-}" ]; then
    KS_PASS="android"
    echo "警告：未设置 KS_PASS，回退到调试默认口令（仅限本地调试；发布前必须用环境变量注入真实口令）" >&2
fi
KEY_ALIAS="${KEY_ALIAS:-androiddebugkey}"
if [ ! -f "$KEYSTORE" ]; then
    echo "→ 生成调试签名（$KEYSTORE）"
    mkdir -p "$(dirname "$KEYSTORE")"
    keytool -genkeypair -keystore "$KEYSTORE" -storetype PKCS12 \
        -storepass "$KS_PASS" -keypass "$KS_PASS" -alias "$KEY_ALIAS" \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi

APK="$OUT_DIR/magpie-android-$VERSION_NAME${OUT_SUFFIX}.apk"
echo "→ apksigner"
"$JAVA" -jar "$BT/lib/apksigner.jar" sign \
    --ks "$KEYSTORE" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
    --ks-key-alias "$KEY_ALIAS" \
    --min-sdk-version 24 --v1-signing-enabled true --v2-signing-enabled true \
    --out "$APK" "$BUILD/aligned.apk"

rm -f "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
echo
echo "APK: $APK（$(du -h "$APK" | cut -f1)）"
