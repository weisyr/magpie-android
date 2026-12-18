# Magpie for Android：在手机上运行 magpie AI 网关

> **Android 客户端 / Android APK/手机版软件** 把 magpie 的本地 AI 网关装进手机：无需 Root、无需 Magisk、无需 Termux 或其他终端 App。
> 非官方移植，magpie 核心与内嵌 Web UI 来自 [yetone/magpie](https://github.com/yetone/magpie)，版权归上游作者所有，使用 MIT License；APK 内保留上游 MIT 许可证全文。
> 此为分支版，主要修改app框架的UI和部分功能为主，不影响magpie核心功能，支持请跳转
> 原作者： [酷安 @图图没耳朵](https://www.coolapk.com/u/1642567)｜[酷安发布帖](https://www.coolapk.com/feed/74938122?s=ZjIxZmUyYjcxOTEwNDdnNmFmMWM1ZTd6a1665)｜

[![GitHub Release](https://img.shields.io/github/v/release/yqing004-boop/magpie-android?label=Release)](https://github.com/yqing004-boop/magpie-android/releases/latest)
[![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&logoColor=white)](https://github.com/yqing004-boop/magpie-android/releases/latest)
[![License](https://img.shields.io/badge/upstream-MIT-blue.svg)](https://github.com/yetone/magpie/blob/main/LICENSE)



QQ 群：**magpie手机移植版**（1053848850）

👉 [点击加入群聊](http://qm.qq.com/cgi-bin/qm/qr?_wv=1027&k=2anVAHj2T9a4GPPPNtL2iIHqctjgYGbQ&authKey=0lMP2nrT%2BvB9ZKIiyDx%2BUPzWA6MhRhSNRtGPIbmmjff0nnVLxHKEObduHhLWFDph&noverify=0&group_code=1053848850)



当前只提供 **Android arm64 / arm64-v8a** 包，最低 Android 7.0（API 24）。下载后直接安装；升级请覆盖安装，不要先卸载，否则 Magpie 的本地配置、账号和数据可能被清除。

> 本项目不是 yetone/magpie 官方发布，也不代表上游作者提供技术支持。只建议从本仓库的 Releases 下载 APK，并核对 Release 页面给出的 SHA-256。
>

### 三种安装包怎么选

每个版本会发多个包，按你的情况选一个就行：

| 包名 | 大小 | 内核 | 插件运行时（bun） | 适合谁 |
|---|---|---|---|---|
| `magpie-android-X.Y.Z.apk`（**完整版**） | 约 99 MB | 内置 | **运行时自动下载**（约 108 MB） | 网络正常、能访问 GitHub 的绝大多数人 |
| `magpie-android-X.Y.Z-bun.apk`（**内置版**） | 约 207 MB | 内置 | **已打包进 APK，装完即可用** | **装插件一直失败 / 卡在下载 / 提示 bun 错误的人** |
| `magpie-android-X.Y.Z-shell.apk`（**轻量包**） | 约 0.9 MB | **不含**，复用手机里已有的内核 | 运行时下载 | 已经装过完整版、只想升级 App 的老用户 |

几点说明：

- **三个包签名相同、包名相同**，互相覆盖安装即可，不要先卸载（卸载会清掉本地配置、账号和数据）。
- **轻量包**只适合「手机上已经有 magpie 内核」的情况。全新安装请用完整版或内置版，否则没有内核跑不起来。
- **内置版和完整版的更新是分开的**：内置版只会更新到内置版，不会把你换回完整版（否则 bun 又没了）。在 App 里「检查 App 更新」会自动按你装的版本找对应的包。
- 为什么会有内置版：magpie 的插件依赖一个 108 MB 的 JS 运行时 `bun`，完整版是运行时再去 GitHub 下载。国内访问 `api.github.com` 常被拒（403），就会卡住。内置版把它直接打进包里，代价是包大 108 MB。


### 配套：后台保活模块

国产系统（小米 / 澎湃OS 等）会冻结后台进程，网关在后台容易掉线。如果遇到这种情况，可以配合安装 LSPosed 保活模块：

**magpie手机版保活模块** → [蓝奏云下载](https://wwbcx.lanzout.com/ix8bu4j3d1qh)　提取码：`awqv`

模块提供：

- **系统级防杀**：拦截系统框架对 magpie 的强制停止与后台清理
- **进程内防自杀**：拦截 `Process.killProcess`（`System.exit` 拦截默认关闭，避免影响正常退出）
- **WakeLock 保持唤醒**：长连接不断
- **Service 自动前台化**：提升进程优先级
- **可选增强心跳**：广播 + TCP 探测

**使用前提与步骤**

1. 设备已安装 [LSPosed](https://github.com/LSPosed/LSPosed)（或 EdXposed）
2. 安装模块 APK
3. 打开 LSPosed 管理器 → 模块 → 启用「magpie手机版保活模块」
4. 作用域勾选 **`com.magpie.android`** 和 **系统框架（android）** —— 只勾前者，系统级防杀不生效
5. 强制停止 magpie 后重新打开（或重启手机）生效

模块设置里可配置目标包名（支持多个）、各项保活开关、WakeLock 间隔与持有时间、心跳 Action 等。

## 上游官方仓库 https://github.com/yqing004-boop/magpie-android  [yetone/magpie](https://github.com/yetone/magpie)

## 它是什么

Magpie 是一个本地 AI 网关：你可以在一个地址上管理供应商、账号、模型和路由，再让本机或局域网里的客户端按 OpenAI / Anthropic / Gemini 等 API 格式调用。

这个仓库做的是 **Android 版 App**：前台服务直接在手机应用私有目录运行 `magpie serve`。
App 界面是**原生绘制**的，不套 WebView——打开 App 就能直接看用量、账号、路由，不用等网页加载。
默认 API 地址是：

```text
http://127.0.0.1:3425/v1
```
```默认密钥
magpie
```
## 适合什么场景

- 想在手机上直接管理 magpie 的供应商、账号、模型、路由、请求和用量；
- 想给手机上的 AI 客户端提供本地 OpenAI 兼容网关；
- 想在同一 Wi‑Fi 下给其他手机或电脑提供网关服务；
- 不想每次上游更新内核都重新下载整个 Android APK。

## 核心特性

- **无需 Root**：不依赖 Magisk、Termux 或额外终端 App。
- **前台服务托管网关**：启动后在手机里运行 magpie 网关，异常退出时会退避重启，连续失败会发通知提醒。
- **原生主界面**：主界面不套 WebView，四个标签页直接读 magpie 的 HTTP 接口绘制。
  - **概览**：时间范围切换、Token / 请求 / 费用 / 缓存命中率 / 输出速度与流量汇总卡、趋势图、按供应商分组的额度卡。
  - **用量**：周期切换、汇总、模型排行、使用者、最近请求。
  - **账号**：供应商与账号两级折叠（带厂商图标与合计）、额度进度、单账号启停、添加供应商。
  - **路由**：实时面板（网关正在做的决定、候选账号高亮、绿色虚线联动）与请求记录（实时 / 今天 / 昨天 / 更早）；点任一条可看该次请求的上下文窗口明细（Token 构成、缓存命中、分项清单，点分项看工具定义与消息原文）。
- **完整网页界面仍然保留**：右上角 ⋮ →「打开控制后台」。插件安装、隐私脱敏、同步备份等深度功能用它。
- **App 内更新内核**：从官方更新源下载 Android arm64 内核，提供断点续传、SHA-256 校验、运行前验证与回滚；内核更新不需要重装 APK。
- **局域网接入**：顶栏「局域网」胶囊可查看并复制局域网 Base URL 与网关密钥；远端客户端仍必须携带已启用的网关密钥。
- **Material 3 界面**：TonalSpot / SPEC 2025 配色、八种种子色、Android 12+ 动态取色。
- **数字单位可切换**：K / M / B ↔ 万 / 亿。
- **后台零唤醒**：切到后台后停止所有长轮询与定时器，返回时自动恢复。
- **Android DNS 适配**：为静态 Go 内核提供本地 HTTP CONNECT 代理，避免 Android 环境中 `/etc/resolv.conf` 缺失造成的域名解析问题。
- **内置 Python 运行时（可选）**：给 magpie 的 `PATH` 里放一个可用的 `python3`，让依赖 python 子进程的插件能跑（典型是 `magpie-duckai`：duck.ai 校验 TLS/H2 指纹，必须用 `curl_cffi` 的 Chrome 指纹发请求）。`BUNDLE_PYTHON=1` 构建时把 Android(bionic) 版 python 打进 APK，首启解到 `files/magpie/python`，并把 `PATH` / `MAGPIE_PYTHON` / `PYTHONHOME` / `LD_LIBRARY_PATH` 一并给到 magpie 进程。

## 界面预览

> 原生主界面（概览 / 用量 / 账号 / 路由）截图。
> 截图中的账号、密钥、局域网 IP 和用量均已打码或使用示例信息。不要把自己的网关密钥或带 `?k=` 的管理页地址公开发布。


## 快速开始

1. 从 [Releases](https://github.com/yqing004-boop/magpie-android/releases/latest) 下载并安装 APK；
2. 打开 App，等待顶部状态显示「运行中」；
3. 在「账号」页添加供应商或登录账号（订阅类账号的登录仍在网页里做：⋮ → 打开控制后台）；
4. 在需要调用模型的客户端中填入 `http://127.0.0.1:3425/v1`；
5. 如需跨设备使用：先在 App 的设置开启「允许局域网访问」，再到 magpie 网页的「网关 → 局域网共享」开启共享并确认网关密钥；顶栏「局域网」可复制给另一台设备使用的 Base URL 与密钥。

## 更新说明

这里有两种不同更新：

| 更新对象 | 入口 | 是否需要重装 APK |
| --- | --- | --- |
| **magpie 内核** | App 右上角菜单 →「检查 magpie 更新」 | 不需要；仅替换应用私有目录中的内核二进制 |
| **Android App** | 更新页 →「检查 App 更新」或 [GitHub Releases](https://github.com/weisyr/magpie-android/releases/latest) | 需要下载新版 APK 并覆盖安装 |

内核更新会进行下载进度、断点续传、SHA-256、版本冒烟测试与备份回滚。App 升级必须保持同一签名，才能在不卸载的情况下保留数据。

## 工作原理

```text
Android App
 ├─ NativeHome：原生主界面（概览 / 用量 / 账号 / 路由），直接读 magpie 的 HTTP 接口
 ├─ MainActivity：WebView → magpie Web UI（默认 3430），从 ⋮ 菜单进
 ├─ GatewayService：前台服务 → magpie serve（默认 API 3425）
 ├─ LocalProxy：为 Android 上的静态 Go 内核提供 DNS/HTTP 代理适配
 └─ Updater：下载、校验、替换、回滚官方 Android arm64 内核
```

默认 API 网关端口为 `3425`，Web UI 为 `3430`。App 的数据在应用私有目录中；开启局域网访问时必须使用网关密钥，不要把密钥或 Web 管理密钥公开给不可信的人。

## 源码与构建

Android 源码在 `app/`。本仓库不提交内核二进制、构建缓存、Android 工具二进制或签名密钥；构建前需要从可信来源准备 Android arm64 的 magpie 内核。

```sh
ANDROID_JAR=/path/to/android.jar \
VERSION_NAME=1.4.2 VERSION_CODE=142 \
sh scripts/build-apk-local.sh
```

产物在 `dist/`。发布者必须安全保管自己的签名密钥，**绝不要把 keystore 提交到公开仓库**。

### 内置 Python 变体

依赖 python 的插件（`magpie-duckai` 这类把 HTTP 传输交给 `curl_cffi` 子进程的）需要
magpie 的 `PATH` 里有 `python3`。壳子默认的 `PATH` 只有 `files/magpie` 和
`/system/bin`，所以默认找不到；`BUNDLE_PYTHON=1` 会把一个 Android 能跑的 python 打进去：

```sh
# 1) 组装 python（从 Termux 的 bionic 包取，patchelf 改成相对 RPATH）
sh scripts/fetch-python-android.sh     # 产物：/tmp/python-stdlib-arm64.tar.gz

# 2) 打成内置 python 的壳子包
SKIP_KERNEL=1 BUNDLE_PYTHON=1 VERSION_NAME=x.y.z \
  sh scripts/build-apk-local.sh        # 产物：dist/...-shell-py.apk
```

首启会把 `bin/python3` 与 `lib/`（含 `libpython3.x.so`、标准库、依赖 `.so`）
解到 `files/magpie/python`，然后：

- `PATH` 前置解释器目录（插件按 `python3 → python → py -3` 探测，第一个就命中）
- `MAGPIE_PYTHON` = 解释器绝对路径
- `PYTHONHOME` = `files/magpie/python`，`LD_LIBRARY_PATH` = 其 `lib/`

不想内置也可以在手机里放一个 Termux 的 python 并把它的 `bin` 加进壳子的 PATH；
`PythonRuntime` 会在 `nativeLibraryDir/libmagpiepython.so`、`files/magpie/python/bin/python3`
和系统 PATH 三处依次找解释器。

> 注意：`curl_cffi` 是带编译扩展的包，Termux 仓库没有现成轮子，Android(bionic) 上要自己编。
> 只装上 python 不会自动让 duckai 可用；这一步需要另外编译 `curl_cffi`（或改用能装它的环境）。

## 来源、许可证与反馈

- magpie 核心与内嵌 Web UI 来自 [yetone/magpie](https://github.com/yetone/magpie)，版权归上游作者所有，使用 MIT License；APK 内保留上游 MIT 许可证全文。
- 本项目是独立、非官方的 Android 版；第三方工具和二进制遵循各自许可证，详见 [第三方声明](THIRD_PARTY_NOTICES.md)。
- 问题反馈请发 [GitHub Issues](https://github.com/yqing004-boop/magpie-android/issues)。
- **侵权联系删除**：如认为本仓库内容或 APK 涉及版权、商标或其他权益问题，请通过 GitHub Issue 联系维护者并说明权利归属及涉及内容；收到后会核实并及时处理。

> 上游App 内有赞赏入口：菜单 → 赞赏作者（含支付宝一键跳转）

