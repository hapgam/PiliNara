import 'package:flutter/foundation.dart';
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:flutter/rendering.dart';
import 'package:flutter/services.dart';
import 'package:flutter/widgets.dart';

import 'hdr_exo_player_controller.dart';

/// HDR/Dolby Vision ExoPlayer 平台视图（SurfaceView 直通显示）。
///
/// 使用裸 [AndroidView]（Flutter 3.44 中 AndroidView 即 Hybrid Composition），
/// 结构对齐 DreamPlayer 实例（mangeshghodke/DreamPlayer 的 ExoPlayerView）：
/// 它用裸 AndroidView + ExoPlayer PlayerView 在真机上正常显示 SDR/HDR。
/// 早期交接文档中「裸 AndroidView → virtual display 黑屏」的教训来自
/// media_kit mpv 直通（VideoOutputSurfaceView）场景，与 ExoPlayer 无关；
/// 而 PlatformViewLink + initExpensiveAndroidView 路径在本项目真机实测
/// 黑屏（SurfaceView 像素丢失），故回归 AndroidView 方案。
///
/// 视频渲染在原生 SurfaceView（系统收到真 HDR/DV 信号），
/// 弹幕/控制层/手势是 Flutter 叠加层（由 PLVideoPlayer 的 Stack 提供）。
class HdrExoPlayerView extends StatefulWidget {
  const HdrExoPlayerView({
    required this.creationParams,
    required this.controller,
    this.onCreated,
    super.key,
  });

  final Map<String, dynamic> creationParams;
  final HdrExoPlayerController controller;
  final ValueChanged<HdrExoPlayerController>? onCreated;

  static const String viewType = 'piliplus/hdr_exo_player';

  @override
  State<HdrExoPlayerView> createState() => _HdrExoPlayerViewState();
}

class _HdrExoPlayerViewState extends State<HdrExoPlayerView> {
  @override
  Widget build(BuildContext context) {
    // 必须用 PlatformViewLink + initExpensiveAndroidView 的纯 Hybrid Composition。
    // 裸 AndroidView 会走 TLHC / Virtual Display，SurfaceView 的独立 Surface
    // 无法被 Flutter 纹理正确合成，HDR dataspace 会被破坏（表现为
    // SurfaceFlinger map unknown Full range -> SDR）。
    // 参考 niuma_player / DreamPlayer 的已验证实现：
    // https://github.com/doubledog789/niuma_player
    return PlatformViewLink(
      viewType: HdrExoPlayerView.viewType,
      surfaceFactory: (context, controller) => AndroidViewSurface(
        controller: controller as AndroidViewController,
        // 视频渲染无需手势；全部触摸交给外层 Flutter 手势层
        // （弹幕点击/亮度音量/seek 等与普通视频完全一致）。
        gestureRecognizers: const <Factory<OneSequenceGestureRecognizer>>{},
        // transparent: 命中测试穿透，触摸事件全部落到 Flutter 层。
        hitTestBehavior: PlatformViewHitTestBehavior.transparent,
      ),
      onCreatePlatformView: (params) {
        final controller = PlatformViewsService.initExpensiveAndroidView(
          id: params.id,
          viewType: HdrExoPlayerView.viewType,
          layoutDirection: TextDirection.ltr,
          // creationParams 携带流参数：原生 init 存 pendingOpen，
          // surface 重建（旋转/全屏切换）时自动恢复播放。
          creationParams: widget.creationParams,
          creationParamsCodec: const StandardMessageCodec(),
          onFocus: () => params.onFocusChanged(true),
        );
        controller.addOnPlatformViewCreatedListener((id) {
          _onPlatformViewCreated(id);
        });
        controller.addOnPlatformViewCreatedListener(params.onPlatformViewCreated);
        controller.create();
        return controller;
      },
    );
  }

  void _onPlatformViewCreated(int id) {
    if (kDebugMode) debugPrint('HdrExoPlayerView created: id=$id');
    // 关键：用 PlatformView 实际分配的 id 绑定通道
    // （不能用自增计数，否则 MethodChannel 找不到原生端）。
    widget.controller.bindViewId(id);
    widget.controller.listen();
    widget.onCreated?.call(widget.controller);
  }

  @override
  void dispose() {
    widget.controller.dispose();
    super.dispose();
  }
}
