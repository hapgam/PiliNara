# HDR / 杜比视界播放（本 fork 新增模块）

本仓库是 [Starfallan/PiliNara](https://github.com/Starfallan/PiliNara) 的 **HDR 播放增强 fork**，
维护者 [hapgam](https://github.com/hapgam)。除 HDR 相关改动、既有 `majia` 包名开关和自建更新源外，
发布版其余功能与上游一致（不含本地自用分支的 DLB 预解码实现）。

- 上游基线：PiliNara **2.2.2**（`661ebe469`，2026-12-24）
  - 上游 2.2.2 已内置：ReBSB 空降助手（`bsb.prts.cc`）默认地址与节点选择/测速、`/api/ready` 状态检查、
    HTTP/2 与仅 http/1.1 节点的兼容（#3712）、第三方 CDN 换源修复、Flutter 3.50.2 / Java 21 升级等。
- 发布分支：`hdr-release-222`，只含 HDR 功能、既有 `majia` 与自建更新源；DLB 只保留扩展接口，不含实现/二进制。
- 同步策略：把 HDR 提交移植到最新 `origin/main`，再按需解决冲突。
- 产物：**每次 Release 同时发布两个 Android arm64 包**，同一版本/构建号/签名，仅 applicationId 不同：
  `com.youku.phone` 马甲包 + `com.example.pilinara.hdr` 独立包（PiliNara 原包名 `com.example.pilinara` 加 `.hdr` 后缀）。

### 每次 Release 双包（Android arm64）

| 渠道 | applicationId | 文件名（`<pili.name>` 形如 `2.2.2-<hash>`） | 说明 |
|---|---|---|---|
| 马甲包 `majia` | `com.youku.phone` | `PiliNara_<pili.name>_hdr_majia_arm64-v8a.apk` | 默认（`android/gradle.properties` 的 `majia=true`）；沿用 ColorOS 帧率白名单包名，**会与手机里已有的优酷视频冲突**（官方签名不同无法覆盖，需卸载其中一个） |
| 独立包 `standalone` | `com.example.pilinara.hdr` | `PiliNara_<pili.name>_hdr_standalone_arm64-v8a.apk` | 构建加 `--android-project-arg hdrStandalone=1`（Gradle 属性 `hdrStandalone`，优先于 `majia`）；与原版 PiliNara、优酷视频均可共存，**推荐不希望影响已有优酷视频的用户使用** |

两包使用同一 testkey 签名（同一 `android/key.properties`），仅包名不同；旧版马甲用户可直接更新 `_hdr_majia` 包，独立包用户后续由更新检查自动选 `_hdr_standalone`。

## 原理概览

PiliNara 默认用 media_kit（mpv）纹理渲染。HDR 视频在这条链路上会被 Flutter 合成/色调映射，
无法真正把 HDR 信号送到屏幕。本 fork 检测到 HDR/DV 后**暂停 mpv，改用原生 ExoPlayer 直通 SurfaceView**：

| 环节 | 实现 |
|---|---|
| 检测 | Dart 监听 mpv `stream.videoParams`（`sigPeak`/`gamma`/`pixelformat`/`primaries`），判定 HDR/DV 后请求切换引擎 |
| 视频输出 | 原生 `HdrPlayerPlatformView`（PlatformView 包名 `piliplus/hdr_exo_player`）内嵌 ExoPlayer media3 1.10.1 的 `PlayerView`/SurfaceView，`mediacodec` 直通（`hdrPassThrough`） |
| 弹幕 | Flutter 弹幕层在 HDR 模式下把弹幕文本转发给原生覆盖层绘制（`addDanmaku` / `clearDanmaku`） |
| 声音 | 附带 Just Player 的 FFmpeg 解码扩展 AAR（`lib-decoder-ffmpeg-release.aar`）；HDR 引擎默认用 media3 + FFmpeg 解码 E-AC3/JOC，遇到不支持的音轨时可由 `hdrAudioUrl` 降级到标准音轨。发布版不含 DLB 实现，杜比全景声听感可能与官方不一致，详见下文 |
| 帧率 | DASH 流的 `frameRate` → `parseHdrFrameRate()` → `hdrFrameRate` → 原生 `Surface.setFrameRate(fps, FIXED_SOURCE, ALWAYS)` 仅对 **>60fps** 生效；`isPlaying` 时每 4 秒心跳重投、seek 后补投；`≤60fps` 不干预 |
| 控制 | `seekTo`/`_seekPlayer`、`setPlaybackSpeed`/`setDefaultSpeed`、`play`/`pause`、弹幕清理、前后台生命周期均转发或适配 HDR 引擎 |
| 设置 | 「设置 → 视频设置 → HDR/杜比视界播放器」开关，`hdrPassThrough` 在 Android 默认开启；副标题提示杜比全景声可能与官方听感不同 |

### 已知限制（如实记录）

- 仅 Android 生效；HDR 模式下视频由原生 SurfaceView 输出，不参与 Flutter 变换（缩放/旋转/截图不走 SDR 路径）。
- 120fps 心跳投票只解决"播放中掉 60"。ColorOS/Oplus 的 **OVFR** 帧率省电策略在部分场景仍会强制切换面板刷新率，
  加上 30fps 内容在系统仲裁下的 30↔60 摇摆，会表现为个别视频偶发卡顿；这是系统策略行为，非 HDR 输出链路故障。
- 若需回退：设置里关闭「HDR/杜比视界播放器」即回到普通 mpv 播放。
- **音频听感**：HDR 直通下杜比全景声由 media3 + FFmpeg 解码，可能与哔哩哔哩官方 App 存在差异（尤其低频/声场）。

### 音频：杜比全景声与 DLB 扩展接口

- 发布版**不包含 DLB（杜比全景声预解码）实现、私有源码或 `.so`**；默认走原始 E-AC3/JOC 音轨 + FFmpeg 扩展。
- 官方 App 使用其自有 DLB 解码/调音，因此同一杜比全景声内容在本引擎上的听感可能与官方不一致。
- 为便于后续扩展，HDR 引擎保留可选接口
  [`DlbAudioHook`](../android/app/src/main/kotlin/com/example/pilinara/DlbAudioHook.kt)：
  - 外部在进程启动时设置 `DlbAudioHook.preparer`（`DlbAudioHook.Preparer`）；
  - HDR 引擎打开流时在 **worker 线程**调用 `prepare(Request(videoUrl, audioUrl, workDir))`，旧请求结果会按序号丢弃；
  - 返回本地可播放文件（建议 s16 stereo 48 kHz WAV）→ 作为音频源，并把 media3 扩展渲染器切为
    `EXTENSION_RENDERER_MODE_OFF`（避免与自定义解码器符号冲突）；
  - 返回 `null` 或未设置 `preparer` → 使用原网络音轨（当前发布版行为）。
- 未设置 `preparer` 时，logcat 打印 `DLB: no preparer installed; 杜比全景声由 ExoPlayer/FFmpeg 解码，听感可能与哔哩哔哩官方不一致`。

## 本 fork 新增/修改的模块

| 文件 | 作用 |
|---|---|
| `android/app/src/main/kotlin/com/example/pilinara/HdrPlayerPlatformView.kt` | HDR 引擎本体：ExoPlayer 构建、HDR 检测后的 SurfaceView 直通、PlatformView 方法通道、弹幕覆盖层、帧率投票与心跳、生命周期、DLB 可选 hook 调用 |
| `android/app/src/main/kotlin/com/example/pilinara/DlbAudioHook.kt` | 可选 DLB 音频预解码扩展接口（发布版无实现） |
| `android/app/src/main/kotlin/com/example/pilinara/MainActivity.kt` | 注册 `piliplus/hdr_exo_player` PlatformView 工厂 |
| `android/app/src/main/res/layout/hdr_exo_player_view.xml` | PlatformView 布局 |
| `android/app/libs/lib-decoder-ffmpeg-release.aar` | FFmpeg 音频解码扩展（杜比 E-AC3 等） |
| `android/app/build.gradle.kts` | media3 1.10.1 依赖、AAR 引入、`majia` / `hdrStandalone` 包名开关 |
| `lib/plugin/pl_player/hdr_player/hdr_exo_player_controller.dart` | Dart 侧控制器：方法通道、`parseHdrFrameRate`、`init`/`open`/`seek`/`setSpeed`/`addDanmaku` 等 |
| `lib/plugin/pl_player/hdr_player/hdr_exo_player_view.dart` | PlatformView 的 Flutter 包装（创建参数、回调） |
| `lib/plugin/pl_player/controller.dart` | 判定 HDR 并请求引擎；把 `hdrFrameRate` 传原生；HDR 激活时把 seek/倍速/播放/暂停等转发原生；释放时清理 |
| `lib/pages/video/controller.dart` | 选流时解析 `firstVideo.frameRate` 写入 `plPlayerController.hdrFrameRate`；`hdrAudioUrl` 音轨降级 |
| `lib/pages/danmaku/view.dart` | HDR 模式下把弹幕列表转发给原生覆盖层 |
| `lib/pages/setting/models/video_settings.dart` | 「HDR/杜比视界播放器」开关项（含官方杜比听感差异提示） |
| `lib/utils/storage_pref.dart`、`lib/utils/storage_key.dart` | `hdrPassThrough` 设置存取（Android 默认 true） |
| `lib/plugin/pl_player/utils/fullscreen.dart` | 自由度更高的全屏方向策略（当前 `const []`，交由系统默认） |
| `lib/http/api.dart`、`lib/common/constants.dart` | 更新源与源码链接指向本 fork（见下） |
| `lib/utils/update.dart` | 内置更新检查；按当前安装包所属渠道筛选 `majia` / `standalone` 资源后匹配 ABI |
| `lib/scripts/build_hdr_release.ps1` | 一次生成 `pili_release.json` 并顺序构建、保存两个 arm64 APK（结束后恢复 `pubspec.yaml`） |
| `docs/HDR.md` | 本文档 |

## 自建更新源

本 fork 的 GitHub Releases 就是 App 内置的更新源：

- 更新检查地址：`https://api.github.com/repos/hapgam/PiliNara/releases`
- 源码/更新日志链接：`https://github.com/hapgam/PiliNara`
- `lib/utils/update.dart` 逻辑：取 releases 列表 → 用 `created_at` 与 `BuildConfig.buildTime` 比较 →
  弹窗 → 用 `package_info_plus` 读取当前包名：`com.youku.phone*` 只排除 `standalone` 资源（兼容旧版无渠道标记的
  `..._hdr_arm64-v8a.apk`），`com.example.pilinara.hdr*` 只匹配含 `standalone` 的资源，未知渠道优先非 `majia`；
  再按设备 ABI 选中资源下载。

> ⚠️ **发版要求（每次两个包）**：
> 1. 文件名必须同时包含渠道标记与 ABI：马甲包 `PiliNara_<pili.name>_hdr_majia_arm64-v8a.apk`，
>    独立包 `PiliNara_<pili.name>_hdr_standalone_arm64-v8a.apk`，且均以 `.apk` 结尾；
> 2. **上传顺序：必须先传马甲包，再传独立包**。GitHub API 资源列表按上传先后返回，旧版 App（≤ `2.2.2-hdr-500`）
>    只按 ABI 取第一个匹配资源，这样旧马甲用户的自动更新仍拿到 `com.youku.phone` 包；独立包从本版起才出现，
>    其内置的新版更新逻辑会按包名选择；
> 3. Release 请勿设为 prerelease（除非用户开启预发布更新）。

发版步骤：

```powershell
# 1) 一键构建两个包（内部调用 build.ps1 android 生成 pili_release.json / 临时改写 pubspec version，
#    必须带 --dart-define-from-file 否则关于页只显示 SNAPSHOT、buildTime=0；脚本结束恢复 pubspec）
lib/scripts/build_hdr_release.ps1 -OutDir build/hdr-release
# 2) 按脚本打印的顺序上传到本仓库 GitHub Releases：先 _hdr_majia_arm64-v8a.apk，后 _hdr_standalone_arm64-v8a.apk
# 3) 上传后核对：两个 asset 都在、Release 非 prerelease、马甲包在资源列表第一位
```

## 构建说明（复现）

- Flutter **3.50.2**（Dart 3.14.2，见 `.fvmrc`）；JDK **21**，Android SDK 36/37、NDK 28.2。
- 先在 Flutter 源码打上游 `lib/scripts/patch.ps1 android` 的补丁集：本版为 **27 个 Flutter 框架补丁**
  （含 `bottom_sheet_android`、`scroll_view`、`navigator`、`predictive_back_page_transitions_builder`）
  + `material_ui-1.13.0` 的 **9 个 material 补丁**；否则会报 `shortestSideOf` / `DraggableScrollableSheetState` 等未定义。
  Windows 上 pub cache 在 `%LOCALAPPDATA%\Pub\Cache`（CI 脚本按 `~/.pub-cache` 写，需手工指定实际 `material_ui-1.13.0` 目录）。
- `flutter pub get` 用默认 pub.dev 即可；直接用 `PUB_HOSTED_URL=pub.flutter-io.cn` 会改写 lock 里所有包的 url/版本。
  2.2.2 版 lock 相对上游只差 `flutter_inappwebview_android/windows` 两项（HDR fork 移除作者 git override，改用 pub 官方版，避免编译失败）。
- 包名：
  - 默认（`android/gradle.properties` 的 `majia=true`）→ `com.youku.phone`（马甲包）；
  - 追加 `--android-project-arg hdrStandalone=1` → `com.example.pilinara.hdr`（独立包，优先于 `majia`）；
  - 去掉 `majia` 且不加 `hdrStandalone` → 标准包名 `com.example.pilinara`。
- `android/app/build.gradle.kts` 已带 `kotlin.incremental=false` 等 Windows 构建兼容配置。
- libmpv jar 由 `media_kit_libs_android_video` 的 Gradle 任务按 sha256 下载（`20260906` 版本）；
  Gradle 首次配置会拉 `default-{arm64-v8a,armeabi-v7a,x86_64}.jar`，直连 GitHub 可能超时，可复用已有缓存或镜像。
