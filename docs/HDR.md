# HDR / 杜比视界播放（本 fork 新增模块）

本仓库是 [Starfallan/PiliNara](https://github.com/Starfallan/PiliNara) 的 **HDR 播放增强 fork**，
维护者 [hapgam](https://github.com/hapgam)。除 HDR 相关改动和自建更新源外，其余功能与上游一致。

- 上游基线：PiliNara **2.2.1** + `feat(player): 支持双指双击快捷开关弹幕 (#534)`（`8bbec15b2`）
- 同步策略：把 HDR 提交 `git rebase` 到最新 `origin/main`，再按需解决冲突
- 产物：仅 Android arm64 的 `com.youku.phone` 马甲包（`majia=true`，ColorOS 帧率白名单包名）

## 原理概览

PiliNara 默认用 media_kit（mpv）纹理渲染。HDR 视频在这条链路上会被 Flutter 合成/色调映射，
无法真正把 HDR 信号送到屏幕。本 fork 检测到 HDR/DV 后**暂停 mpv，改用原生 ExoPlayer 直通 SurfaceView**：

| 环节 | 实现 |
|---|---|
| 检测 | Dart 监听 mpv `stream.videoParams`（`sigPeak`/`gamma`/`pixelformat`/`primaries`），判定 HDR/DV 后请求切换引擎 |
| 视频输出 | 原生 `HdrPlayerPlatformView`（PlatformView 包名 `piliplus/hdr_exo_player`）内嵌 ExoPlayer media3 1.10.1 的 `PlayerView`/SurfaceView，`mediacodec` 直通（`hdrPassThrough`） |
| 弹幕 | Flutter 弹幕层在 HDR 模式下把弹幕文本转发给原生覆盖层绘制（`addDanmaku` / `clearDanmaku`） |
| 声音 | 附带 Just Player 的 FFmpeg 解码扩展 AAR（`lib-decoder-ffmpeg-release.aar`）；遇到 ExoPlayer 不支持的杜比 E-AC3 轨时降级到标准音轨（`hdrAudioUrl`） |
| 帧率 | DASH 流的 `frameRate` → `parseHdrFrameRate()` → `hdrFrameRate` → 原生 `Surface.setFrameRate(fps, FIXED_SOURCE, ALWAYS)` 仅对 **>60fps** 生效；`isPlaying` 时每 4 秒心跳重投、seek 后补投；`≤60fps` 不干预 |
| 控制 | `seekTo`/`_seekPlayer`、`setPlaybackSpeed`/`setDefaultSpeed`、`play`/`pause`、弹幕清理、前后台生命周期均转发或适配 HDR 引擎 |
| 设置 | 「设置 → 视频设置 → HDR/杜比视界播放器」开关，`hdrPassThrough` 在 Android 默认开启 |

### 已知限制（如实记录）

- 仅 Android 生效；HDR 模式下视频由原生 SurfaceView 输出，不参与 Flutter 变换（缩放/旋转/截图不走 SDR 路径）。
- 120fps 心跳投票只解决"播放中掉 60"。ColorOS/Oplus 的 **OVFR** 帧率省电策略在部分场景仍会强制切换面板刷新率，
  加上 30fps 内容在系统仲裁下的 30↔60 摇摆，会表现为个别视频偶发卡顿；这是系统策略行为，非 HDR 输出链路故障。
- 若需回退：设置里关闭「HDR/杜比视界播放器」即回到普通 mpv 播放。

## 本 fork 新增/修改的模块

| 文件 | 作用 |
|---|---|
| `android/app/src/main/kotlin/com/example/pilinara/HdrPlayerPlatformView.kt` | HDR 引擎本体：ExoPlayer 构建、HDR 检测后的 SurfaceView 直通、PlatformView 方法通道、弹幕覆盖层、帧率投票与心跳、生命周期 |
| `android/app/src/main/kotlin/com/example/pilinara/MainActivity.kt` | 注册 `piliplus/hdr_exo_player` PlatformView 工厂 |
| `android/app/src/main/res/layout/hdr_exo_player_view.xml` | PlatformView 布局 |
| `android/app/libs/lib-decoder-ffmpeg-release.aar` | FFmpeg 音频解码扩展（杜比 E-AC3 等） |
| `android/app/build.gradle.kts` | media3 1.10.1 依赖、AAR 引入、`majia` 包名开关 |
| `lib/plugin/pl_player/hdr_player/hdr_exo_player_controller.dart` | Dart 侧控制器：方法通道、`parseHdrFrameRate`、`init`/`open`/`seek`/`setSpeed`/`addDanmaku` 等 |
| `lib/plugin/pl_player/hdr_player/hdr_exo_player_view.dart` | PlatformView 的 Flutter 包装（创建参数、回调） |
| `lib/plugin/pl_player/controller.dart` | 判定 HDR 并请求引擎；把 `hdrFrameRate` 传原生；HDR 激活时把 seek/倍速/播放/暂停等转发原生；释放时清理 |
| `lib/pages/video/controller.dart` | 选流时解析 `firstVideo.frameRate` 写入 `plPlayerController.hdrFrameRate`；`hdrAudioUrl` 音轨降级 |
| `lib/pages/danmaku/view.dart` | HDR 模式下把弹幕列表转发给原生覆盖层 |
| `lib/pages/setting/models/video_settings.dart` | 「HDR/杜比视界播放器」开关项 |
| `lib/utils/storage_pref.dart`、`lib/utils/storage_key.dart` | `hdrPassThrough` 设置存取（Android 默认 true） |
| `lib/plugin/pl_player/utils/fullscreen.dart` | 自由度更高的全屏方向策略（当前 `const []`，交由系统默认） |
| `lib/http/api.dart`、`lib/common/constants.dart` | 更新源与源码链接指向本 fork（见下） |
| `docs/HDR.md` | 本文档 |

## 自建更新源

本 fork 的 GitHub Releases 就是 App 内置的更新源：

- 更新检查地址：`https://api.github.com/repos/hapgam/PiliNara/releases`
- 源码/更新日志链接：`https://github.com/hapgam/PiliNara`
- `lib/utils/update.dart` 逻辑：取 releases 列表 → 用 `created_at` 与 `BuildConfig.buildTime` 比较 →
  弹窗 → 自动选择文件名包含设备 ABI（如 `arm64-v8a`）的 APK asset 下载。

> ⚠️ **发版要求**：上传的 APK 文件名必须包含 ABI 字样（推荐 `PiliNara_<版本>_hdr_arm64-v8a.apk`），
> 否则内置更新弹窗选不到自动下载资源；Release 请勿设为 prerelease（除非用户开启预发布更新）。

发版步骤：

```powershell
# 1) 生成版本信息（版本号/构建号 = 提交数/commit hash/构建时间）
lib/scripts/build.ps1 android
# 2) 构建（必须带 --dart-define-from-file，否则关于页只显示 SNAPSHOT、buildTime=0，更新比较会失效）
flutter build apk --release --target-platform android-arm64 --dart-define-from-file=pili_release.json
# 3) 上传 build/app/outputs/flutter-apk/app-release.apk 到本仓库 GitHub Releases
```

## 构建说明（复现）

- Flutter **3.47.9**。上游 `lib/scripts/patch.ps1 android` 的 SDK 补丁集（含 `media_query.patch`）与
  `material_ui`（1.11.0，android 的 9 个 material 补丁）必须先打好；否则会报 `shortestSideOf` /
  `TabBarView.horizontalDragGestureRecognizer` 未定义。
- JDK 17，Android SDK 36/37。
- 包名：`android/gradle.properties` 里的 `majia=true` → `com.youku.phone`；
  去掉该属性则输出标准包名 `com.example.pilinara`。
- `android/app/build.gradle.kts` 已带 `kotlin.incremental=false` 等 Windows 构建兼容配置。
- libmpv jar 由 `media_kit_libs_android_video` 的 Gradle 任务按 sha256 下载（`20260906` 版本）。
