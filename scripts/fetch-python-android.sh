#!/bin/sh
# 组装一个能在 Android 上跑的 python3，供 magpie 的插件（如 magpie-duckai）spawn。
#
# 为什么要自己组：Android 用 bionic，桌面 Linux 的 glibc python 跑不了；Termux 的
# python 是 bionic 构建，正好能用。但 Termux 的二进制里 RPATH 写死了
# /data/data/com.termux/files/usr/lib，装到别的 App 里就找不到库，所以这里用
# patchelf 把 RPATH 改成相对自身，随插件目录走。
#
# 产物（给 scripts/build-apk-local.sh 用）：
#   /tmp/python3-android            解释器本体（构建时塞进 lib/arm64-v8a/libmagpiepython.so）
#   /tmp/python-stdlib-arm64.tar.gz 解释器 + 标准库 + 依赖 .so（首启解到 files/magpie/python）
#
# 用法：
#   sh scripts/fetch-python-android.sh
#   BUNDLE_PYTHON=1 sh scripts/build-apk-local.sh
#
# 环境变量：
#   PY_VER      Termux python 版本（默认取仓库里的最新）
#   OUT_BIN     解释器输出路径（默认 /tmp/python3-android）
#   OUT_TAR     输出路径（默认 /tmp/python-stdlib-arm64.tar.gz）
#   TERMUX_REPO Termux 仓库地址（默认官方 main）
set -eu

OUT_BIN="${OUT_BIN:-/tmp/python3-android}"
OUT_TAR="${OUT_TAR:-/tmp/python-stdlib-arm64.tar.gz}"
REPO="${TERMUX_REPO:-https://packages.termux.dev/apt/termux-main}"
WORK="${WORK:-/tmp/magpie-py-build}"

command -v patchelf >/dev/null 2>&1 || { echo "缺 patchelf（apt-get install patchelf）" >&2; exit 1; }
command -v xz >/dev/null 2>&1 || { echo "缺 xz（apt-get install xz-utils）" >&2; exit 1; }

rm -rf "$WORK"
mkdir -p "$WORK/debs" "$WORK/root" "$WORK/stage"

echo "→ 取 Termux 包索引"
curl -fsSL --max-time 60 "$REPO/dists/stable/main/binary-aarch64/Packages" -o "$WORK/Packages"
[ -s "$WORK/Packages" ] || { echo "包索引为空，检查网络或 TERMUX_REPO" >&2; exit 1; }

# 从索引里读一个包的 Filename / Depends
field() {
    # $1=package  $2=field
    awk -v pkg="$1" -v fld="$2" '
        BEGIN { RS=""; FS="\n" }
        {
            hit=0; val=""
            for (i=1;i<=NF;i++) {
                if ($i ~ "^Package: " pkg "$") hit=1
            }
            if (hit) {
                for (i=1;i<=NF;i++) {
                    if ($i ~ "^" fld ": ") { sub("^" fld ": ", "", $i); val=$i }
                }
                print val
                exit
            }
        }' "$WORK/Packages"
}

PY_FILENAME="$(field python Filename)"
[ -n "$PY_FILENAME" ] || { echo "索引里没有 python 包" >&2; exit 1; }
PY_DEPS="$(field python Depends)"
echo "   python: $PY_FILENAME"
echo "   依赖: $PY_DEPS"

# 依赖闭包（只取一层；Termux 的 python 依赖都是叶子库，够用）
QUEUE="$PY_DEPS"
SEEN=" python "
FILES="$PY_FILENAME"
while [ -n "$QUEUE" ]; do
    dep="$(printf '%s' "$QUEUE" | sed 's/,/ /g' | awk '{print $1}')"
    QUEUE="$(printf '%s' "$QUEUE" | sed 's/,/ /g' | awk '{$1=""; sub(/^ +/,""); print}')"
    [ -n "$dep" ] || break
    # 去掉版本约束 (>= 1:4.1.1)
    dep="$(printf '%s' "$dep" | sed 's/[(<>=].*//')"
    case "$SEEN" in *" $dep "*) continue;; esac
    SEEN="$SEEN$dep "
    fn="$(field "$dep" Filename)"
    [ -n "$fn" ] || continue
    FILES="$FILES
$fn"
    sub="$(field "$dep" Depends)"
    [ -n "$sub" ] && QUEUE="$QUEUE $sub"
done

echo "→ 下载并解开 $(printf '%s' "$FILES" | wc -l) 个包"
for fn in $FILES; do
    base="$(basename "$fn")"
    [ -f "$WORK/debs/$base" ] && continue
    echo "   $base"
    curl -fsSL --max-time 180 "$REPO/$fn" -o "$WORK/debs/$base" || { echo "下载失败: $fn" >&2; exit 1; }
    # deb 是 ar 归档；环境里没有 binutils 时用 python 拆
    d="$(python3 - "$WORK/debs/$base" "$WORK/debs" <<'PY'
import sys, os
deb, outdir = sys.argv[1], sys.argv[2]
with open(deb, 'rb') as f:
    magic = f.read(8)
    if magic != b'!<arch>\n':
        raise SystemExit('not an ar archive: ' + deb)
    while True:
        hdr = f.read(60)
        if len(hdr) < 60:
            break
        name = hdr[0:16].decode('utf8', 'replace').strip().rstrip('/')
        size = int(hdr[48:58].decode('ascii').strip() or 0)
        body = f.read(size)
        if name.startswith('data.tar'):
            dst = os.path.join(outdir, name)
            with open(dst, 'wb') as o:
                o.write(body)
            print(dst)
            break
        if size % 2 == 1:
            f.read(1)
PY
)"
    [ -n "$d" ] || { echo "包里没有 data.tar: $base" >&2; exit 1; }
    tar -xf "$d" -C "$WORK/root" 2>/dev/null || tar -xJf "$d" -C "$WORK/root"
    rm -f "$d"
done

PYBIN="$(find "$WORK/root" -path '*/bin/python3*' -type f -o -path '*/bin/python3*' -type l 2>/dev/null | head -1)"
[ -n "$PYBIN" ] || { echo "解出来的包找不到 bin/python3" >&2; exit 1; }
PYDIR="$(dirname "$PYBIN")"
PREFIX="$(dirname "$PYDIR")"
echo "   python 在 $PYBIN（prefix=$PREFIX）"

# 组装 stage：解释器 + lib/（含 stdlib 与依赖 .so）
STAGE="$WORK/stage"
mkdir -p "$STAGE/lib" "$STAGE/bin"
cp -L "$PYBIN" "$STAGE/bin/python3"
chmod +x "$STAGE/bin/python3"

# 依赖 .so 与 libpython
find "$PREFIX/lib" -maxdepth 1 -type f \( -name '*.so' -o -name '*.so.*' \) -exec cp -L {} "$STAGE/lib/" \; 2>/dev/null || true
# 标准库
if [ -d "$PREFIX/lib/python3.14" ]; then
    cp -a "$PREFIX/lib/python3.14" "$STAGE/lib/"
elif ls "$PREFIX"/lib/python3.* >/dev/null 2>&1; then
    for d in "$PREFIX"/lib/python3.*; do cp -a "$d" "$STAGE/lib/"; done
fi
# termux 的 libpython 也可能在 lib/ 下，已在上面覆盖

# RPATH 改成相对自身：$ORIGIN/../lib，这样整个目录搬到哪里都能跑
patchelf --set-rpath '$ORIGIN/../lib' "$STAGE/bin/python3" || true
for so in "$STAGE"/lib/*.so "$STAGE"/lib/*.so.*; do
    [ -f "$so" ] || continue
    patchelf --set-rpath '$ORIGIN' "$so" 2>/dev/null || true
done

# 如果 python 依赖 libpython3.x.so，确认在 stage/lib 里
if command -v readelf >/dev/null 2>&1; then
    need="$(readelf -d "$STAGE/bin/python3" 2>/dev/null | awk '/NEEDED/ {print $NF}' | tr -d '[]' | grep -i '^libpython' || true)"
    if [ -n "$need" ] && [ ! -f "$STAGE/lib/$need" ]; then
        echo "   注意：缺 $need（scipy/venv 可能受影响，基础 import 一般没事）"
    fi
fi

cp "$STAGE/bin/python3" "$OUT_BIN"
chmod +x "$OUT_BIN"
( cd "$STAGE" && tar -czf "$OUT_TAR" bin lib )
echo "→ 产物："
ls -la "$OUT_BIN" "$OUT_TAR"
echo "   标准库包内含 bin/python3 + lib/，首启解到 files/magpie/python（targetSdk 28 允许在私有目录 exec）"
echo
echo "下一步：BUNDLE_PYTHON=1 sh scripts/build-apk-local.sh"
