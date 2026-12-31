# Magpie Android · 手机上的本地 AI 网关

> 独立维护的 Android 客户端（包名 `com.magpie.android.mod`）：原生界面、无需 Root、无需 Magisk、无需 Termux，安装即用。

[![GitHub Release](https://img.shields.io/github/v/release/weisyr/magpie-android?label=Release)](https://github.com/weisyr/magpie-android/releases/latest)
[![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&logoColor=white)](https://github.com/weisyr/magpie-android/releases/latest)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

Magpie 是一个本地 AI 网关：在一个地址上管理供应商、账号、模型和路由，再让本机或局域网里的客户端按 OpenAI / Anthropic / Gemini 等 API 格式调用。

这个仓库做的是它的 **Android 版**：前台服务直接在手机应用私有目录运行 magpie，界面用原生绘制，不套 WebView——打开 App 就能看用量、账号、签到、脱敏、路由，不用等网页加载。

默认 API 地址与密钥：

```text
http://127.0.0.1:3425/v1
密钥：magpie
```

## 专属能力（本客户端独有）

- **原生五标签主界面（无 WebView）**：概览 / 用量 / 账号 / 脱敏 / 路由，直接读 magpie 的 HTTP 接口绘制。
- **多供应商签到站 + 签到状态检查**：支持 WorkBuddy（签到、领/派旅行、盲盒、抽奖）、商汤小浣熊、豆包工作、明珠Ai、Trae、MiniMax、Qoder 等；自动排队签到、失败退避重试、单条/全部补签；一天一账号一条日志，积分 / 额度 / token 分单位显示。
- **豆包工作静默签到（壳子代签）**：不用打开网页、不用重新登录。读取插件保管库 Cookie，用隐藏 WebView 打开活动页点签到卡片，签完把新 Cookie 回写保管库；多账号按 uid 对号，对不上停手不签错账号；支持手动补签和壳内登录兜底。
- **商汤小浣熊静默领取**：隐藏 WebView 自动滑块领取，不弹网页界面。
- **MCP 工具模型管理**：给看图 / 生图 / 生视频 / 语音转文字 / 文字转语音 / 联网搜索分别选择模型，并给出本地 MCP 端点（`/mcp/magpie/vision`、`/mcp/magpie/image`、`/mcp/magpie/web-search`）。
- **供应商管理**：自定义供应商（任意 OpenAI / Anthropic / Gemini 兼容地址）、粘贴添加（url+key、curl 命令、env 行一键识别）、套餐 / 发现 / 已安装分区、额度进度卡、单账号启停。
- **控制台**：外观设置、数据管理、后台保活、链接诊断、系统设置、更新、高级，一页收齐。
- **后台保活组合**：悬浮球（可设透明热区）、无障碍保活、自动复活、冻结防护，专治国产 ROM 息屏后掐网关。
- **原生脱敏页**：统计「没让厂商看到的东西」（总数、不同值、请求数、按天柱图），并可查看每条请求的脱敏明细。
- **原生路由面板**：网关正在做的决定、候选账号高亮、请求流水（实时 / 今天 / 昨天 / 更早）；点任一条看上下文窗口明细（Token 构成、缓存命中、工具定义与消息原文）。
- **备份与诊断**：原生导入 / 导出 magpie 备份、一键收集脱敏错误诊断、App 内更新内核与 App 自身、断点续传与 SHA-256 校验。
- **细节**：Material 3 界面（TonalSpot / 八套种子色 / 动态取色）、数字单位 K/M/B ↔ 万/亿 切换、后台零唤醒、Android DNS 本地代理适配。

## 界面预览

<table>
<tr>
<td width="33%"><img src="images/overview.jpg" width="100%"><br>概览</td>
<td width="33%"><img src="images/accounts-checkin.jpg" width="100%"><br>账号 · 签到状态</td>
<td width="33%"><img src="images/mcp.jpg" width="100%"><br>MCP 管理</td>
</tr>
<tr>
<td width="33%"><img src="images/providers.jpg" width="100%"><br>供应商管理</td>
<td width="33%"><img src="images/console.jpg" width="100%"><br>控制台</td>
<td width="33%"><img src="images/provider-login.jpg" width="100%"><br>账号登录 / 额度</td>
</tr>
</table>

> 截图中的账号、密钥、局域网 IP 与用量已打码或使用示例信息。不要把自己的网关密钥或带 `?k=` 的管理页地址公开发布。

## 下载与安装

- 只建议从 [Releases](https://github.com/weisyr/magpie-android/releases/latest) 下载 APK，并核对 Release 页面给出的 SHA-256。
- 仅提供 **Android arm64 / arm64-v8a**，最低 Android 7.0（API 24）。
- 当前发布的是 **轻量壳子包**（约 0.9 MB，不含内核）：适合设备上已有 magpie 内核的用户覆盖安装升级；全新安装请先准备好内核，再在 App 内「更新」中安装/更新内核。
- 升级请**覆盖安装**，不要先卸载，否则本地配置、账号和数据可能被清除；所有版本同签名、同包名。

安装步骤：

1. 下载并安装 APK；
2. 打开 App，等待顶部状态显示「运行中」；
3. 在「账号」页添加供应商或登录账号（订阅类账号登录走网页：右上角 ⋮ →「打开控制后台」）；
4. 在客户端中填入 `http://127.0.0.1:3425/v1`，密钥 `magpie`；
5. 跨设备使用：先在设置里开启「允许局域网访问」，再到网页「网关 → 局域网共享」开启共享并确认网关密钥；顶栏「局域网」胶囊可复制 Base URL 与密钥。

## 后台保活

国产系统（小米 / 澎湃OS 等）会冻结后台进程导致网关掉线，可在「控制台 → 后台保活」里开启：

- **悬浮球**：可拖动圆形按钮，支持相册图标或透明热区；有可见悬浮窗时系统冻结判定更宽松。
- **无障碍保活 / 自动复活 / 冻结防护**：进程被清后自动拉起，长连接保持。
- 也可配合 LSPosed 保活模块：**magpie手机版保活模块** → [蓝奏云下载](https://wwbcx.lanzout.com/ix8bu4j3d1qh)　提取码：`awqv`
  - 前提：设备已安装 LSPosed（或 EdXposed）；安装模块后在 LSPosed 启用，作用域勾选 `com.magpie.android` 与系统框架（android），强制停止 magpie 后重开或重启生效。

## 更新说明

| 更新对象 | 入口 | 是否需要重装 APK |
| --- | --- | --- |
| magpie 内核 | App 右上角菜单 →「检查 magpie 更新」 | 不需要，只替换应用私有目录里的内核 |
| Android App | 更新页 →「检查 App 更新」或 [GitHub Releases](https://github.com/weisyr/magpie-android/releases/latest) | 需要下载新 APK 覆盖安装 |

内核更新支持下载进度、断点续传、SHA-256 校验、运行前冒烟测试与备份回滚。App 升级必须保持同一签名，才能在不卸载的情况下保留数据。

## 工作原理

```text
Android App
 ├─ NativeHome：原生主界面（概览 / 用量 / 账号 / 脱敏 / 路由），直接读 magpie 的 HTTP 接口
 ├─ Checkin / DoubaoClaim / XhxClaim：多供应商签到站（含豆包、小浣熊壳内静默代签）
 ├─ McpManageActivity：MCP 工具模型管理与本地 MCP 端点
 ├─ MainActivity：WebView → magpie Web UI（默认 3430），从 ⋮ 菜单进
 ├─ GatewayService：前台服务 → magpie serve（默认 API 3425）
 ├─ LocalProxy：为 Android 上的静态 Go 内核提供 DNS / HTTP 代理适配
 └─ Updater：下载、校验、替换、回滚内核
```

默认 API 网关端口 `3425`，Web UI `3430`。数据都在应用私有目录；开启局域网访问时必须携带网关密钥，不要把密钥或 Web 管理地址公开给不可信的人。

## 源码与构建

Android 源码在 `app/`。本仓库不提交内核二进制、构建缓存、Android 工具二进制或签名密钥；构建前需要从可信来源准备 Android arm64 的 magpie 内核。

```sh
ANDROID_JAR=/path/to/android.jar \
VERSION_NAME=1.8.417 VERSION_CODE=18417 \
sh scripts/build-apk-local.sh
```

产物在 `dist/`。发布者必须安全保管自己的签名密钥，**绝不要把 keystore 提交到公开仓库**。

## 许可证与反馈

- 本项目以 MIT License 发布，详见 [LICENSE](LICENSE)；第三方工具和二进制遵循各自许可证，见 [第三方声明](THIRD_PARTY_NOTICES.md)。
- 问题反馈请发 [GitHub Issues](https://github.com/weisyr/magpie-android/issues)。
