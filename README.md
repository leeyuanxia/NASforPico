# HomeNAS 空间影院 (NASforPico · PICO OS 6 Spatial App)

基于 **PICO Spatial SDK 6.3.4**（Android API 35 / Kotlin / Pure SpatialUI `PicoTheme` / Spatial ECS / OpenGL ES 2.0）构建的原生空间影院应用。支持直连电脑局域网文件服务与头显本机文件双源浏览、4K HDR / 杜比全景声硬件解码播放、**纯端侧 GPU 实时双眼视差 2D→3D**、**5 大真 16K 实景沉浸影厅**（结合 PICO 眼动/头追注视点流式省显存），并**内置零依赖电脑端一键部署包**。

## 核心特性

- **内置电脑端一键部署（免装 Python，解压双击即用）**：
  - 应用内（登录页右侧显著卡片 & 文件库侧边栏）可一键将 `HomeNAS-PC-Server.zip` 导出至头显 `Download/` 目录。
  - 通过 USB 数据线或 QQ / 微信 / PICO 互联传到电脑，解压后双击 `双击一键启动_HomeNAS.bat`（Windows 自动放行防火墙 TCP `8080` 端口，内置 `.NET` 原生引擎与 Python 3 双引擎；macOS / Linux 运行 `macOS_Linux一键启动.sh`）。
  - 首次启动自动在用户本机随机生成 6 位访问密码（`homenas_config.json`），全程仅在局域网内只读传输。
- **双源空间媒体库**：
  - 支持「电脑 NAS / 头显本机文件」无缝切换，提供快捷目录、全盘容量进度条、网格/列表视图、媒体筛选、目录递归搜索、缩略图缓存、文本预览及跨会话断点续播记忆。
- **真 16K 实景沉浸影院 + 眼动/头追注视点显存优化**：
  - 内置 7 大影院空间：真实透视、暗黑影院、蔚蓝海湾（4:4:4 精校）、梅里金山（卡瓦格博 6740m 偏侧拔地而起）、暖阳草原、璀璨银河、静湖星夜。
  - 默认开启注视点动态流式补丁（`4K` 完整外球 + `3072×2048` 局部原生 16K 补丁），优先使用 PICO `EyeTrackingProvider`（授权后启用），自动无缝回退 `HMDTrackingProvider` 头追，显存从静态 `288 MB` 降至 `56–80 MB`（节省约 72%–81%）。
- **纯端侧实时双眼视差 2D→3D 与专业影音**：
  - 硬件/软件解码自由切换、HDR 影院增强、60/72fps 补帧、FFmpeg Dolby/DTS 多声道空间音频下混、内嵌 PGS 图形字幕与外挂 SRT/ASS 字幕、实时立体深度与汇聚出屏调节。

## 源码构建（Android Spatial）

```bash
# 编译 Release APK（Vibe Lab 云端签名）
./gradlew assembleRelease

# 运行单元测试与编译 Debug APK
./gradlew testDebugUnitTest assembleDebug
```

## 电脑端源码说明

`pc_server/` 目录提供跨平台局域网只读服务端源码（`homenas_server.py`、`homenas_win_server.ps1`、`双击一键启动_HomeNAS.bat`、`防火墙放行8080端口.bat`、`macOS_Linux一键启动.sh`），已同步打包至 `app/src/main/assets/pc_server/HomeNAS-PC-Server.zip` 供头显端一键导出。
