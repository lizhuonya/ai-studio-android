# AI Studio Android 客户端（`com.aistudio.client`）

专为 **Google AI Studio** (`https://aistudio.google.com`) 封装的独立 Android 客户端，基于 **Mozilla GeckoView 134**（`arm64-v8a`）内核。

## 核心特性

1. **稳定通过 Google 登录 & 长期免登**
   - 内置完整 GeckoView（独立 Firefox 134 内核），原生绕开系统 WebView 的 `403 disallowed_useragent` 限制。
   - 独立持久化 Profile，Cookie 与登录态长期保留；内置 WebExtension 严格排除 Google 登录域名。
2. **移动端竖屏体验适配（英文原版，无汉化）**
   - 全屏 Edge-to-Edge 沉浸式布局与软键盘自动避让（`100dvh` + `adjustResize`）。
   - 轻量 CSS 注入修正小屏溢出与安全区，支持一键切换「移动 / 桌面宽屏视图」。
3. **多模态上传、下载导出与 Live API 音视频**
   - 完整实现 SAF 多文件上传（图片/PDF/音视频/文档）。
   - 接管 `http/https`、`data:` 及 `blob:` 文件导出并保存到系统 `Downloads/AIStudio/`。
   - 完整桥接 `CAMERA` 与 `RECORD_AUDIO` 运行时权限，支持 AI Studio 实时音视频功能。
4. **后台保活与原生语音输入**
   - 轻量前台服务 + 安全超时 WakeLock，防止长流式输出切后台断连；支持状态栏快捷操作。
   - 悬浮球长按或控制台点击「语音」，优先调用系统语音弹窗（无弹窗自动降级为应用内识别），一键注入 AI Studio 输入框。
5. **精致毛玻璃控制台 & 多主题**
   - 可拖拽贴边半隐悬浮球，轻点唤出控制台（星夜 / 纯黑 / 浅纸 / 壁纸动态取色，紧凑 / 标准 / 舒适字号）。
6. **GitHub Releases 自动发布与增量更新**
   - 采用 `AISDLT01` 协议生成多基线 `.aisdelta` 增量补丁，应用内自动检查并优先增量升级（校验失败自动回落整包）。

## 编译与发布

- **本地编译 APK**：`.\build_apk.ps1`（产物：`AIStudio-v<version>-arm64.apk`，自动保留最近 3 个历史版本用于多基线增量补丁）
- **发布到 GitHub Releases**：`.\publish_release.ps1`（首次建仓可附加 `-CreateRepoIfMissing`）
- **增量补丁工具**：`tools/apk_delta.py`（纯 Python 标准库实现 `diff` / `apply` / `manifest`）
