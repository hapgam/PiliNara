import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

/// 与原生 HdrPlayerPlatformView（ExoPlayer + SurfaceView）的通道封装。
///
/// 双向同步：
///  - Dart → Native: open / play / pause / seekTo / setSpeed / setVolume /
///    setMuted / setResizeMode / dispose
///  - Native → Dart: {state, playing, positionMs, durationMs, buffering,
///    ended, videoWidth, videoHeight, colorTransfer, error, errorMessage}
///
/// 播放控制由 Flutter 手势层调用，事件写回 PlPlayerController 的 Rx 状态，
/// 弹幕/进度条/心跳因此与 mpv 引擎行为一致（用户无感知引擎切换）。
///
/// 注意：viewId 必须以 PlatformView 实际分配的 id 为准（onCreatePlatformView
/// 的 params.id），不能用自增计数器——否则 MethodChannel 找不到原生端。
class HdrExoPlayerController {
  HdrExoPlayerController([this.viewId = 0]);

  int viewId;
  MethodChannel? _channel;
  EventChannel? _events;
  StreamSubscription? _eventSub;

  /// 绑定 PlatformView 真实 id（onCreatePlatformView 时调用）；
  /// id 变化时重建通道。
  void bindViewId(int id) {
    if (id == viewId && _channel != null) return;
    viewId = id;
    _channel = null;
    _events = null;
    _eventSub?.cancel();
    _eventSub = null;
  }

  MethodChannel get _methodChannel =>
      _channel ??= MethodChannel('piliplus/hdr_exo_$viewId');

  EventChannel get _eventChannel =>
      _events ??= EventChannel('piliplus/hdr_exo_events_$viewId');

  /// 事件回调（主线程）
  void Function(HdrExoEvent event)? onEvent;

  /// 开始监听原生事件（view attach 后调用一次）。
  void listen() {
    _eventSub ??= _eventChannel.receiveBroadcastStream().listen((raw) {
      if (raw is Map) {
        onEvent?.call(HdrExoEvent.fromMap(Map<dynamic, dynamic>.from(raw)));
      }
    });
  }

  Future<void> open({
    required String videoUrl,
    String? audioUrl,
    String? referer,
    String? cookie,
    String? userAgent,
    String? title,
    Duration position = Duration.zero,
    double speed = 1.0,
    double? frameRate,
  }) async {
    await _methodChannel.invokeMethod('open', {
      'videoUrl': videoUrl,
      'audioUrl': audioUrl,
      'referer': referer,
      'cookie': cookie,
      'userAgent': userAgent,
      'title': title,
      'positionMs': position.inMilliseconds,
      'speed': speed,
      // MOD: 内容帧率（120fps 等），原生端据此向 SurfaceFlinger 投票切刷新率
      if (frameRate != null) 'frameRate': frameRate,
    });
  }

  Future<void> play() => _methodChannel.invokeMethod('play');
  Future<void> pause() => _methodChannel.invokeMethod('pause');

  Future<void> seekTo(Duration position) =>
      _methodChannel.invokeMethod('seekTo', {'positionMs': position.inMilliseconds});

  Future<void> setSpeed(double speed) =>
      _methodChannel.invokeMethod('setSpeed', {'speed': speed});

  Future<void> setVolume(double volume) =>
      _methodChannel.invokeMethod('setVolume', {'volume': volume});

  Future<void> setMuted(bool muted) =>
      _methodChannel.invokeMethod('setMuted', {'muted': muted});

  /// 0=contain 1=zoom(crop) 2=fill(stretch) 3=fixedWidth 4=fixedHeight
  Future<void> setResizeMode(int mode) =>
      _methodChannel.invokeMethod('setResizeMode', {'mode': mode});

  Future<void> setFrameRateStrategyOn(bool on) =>
      _methodChannel.invokeMethod('setFrameRateStrategyOn', {'on': on});

  /// 原生弹幕：设置字体缩放、显示区域、透明度、描边。
  Future<void> setDanmakuConfig({
    required double fontSizeScale,
    required double area,
    required double opacity,
    required double strokeWidth,
  }) =>
      _methodChannel.invokeMethod('setDanmakuConfig', {
        'fontSizeScale': fontSizeScale,
        'area': area,
        'opacity': opacity,
        'strokeWidth': strokeWidth,
      });

  /// 原生弹幕：把一条弹幕交给 PlatformView 内嵌的原生绘制层。
  Future<void> addDanmaku({
    required String text,
    required int color,
    required int mode,
    required double fontSize,
    required int startPositionMs,
    int durationMs = 8000,
    int staticDurationMs = 4000,
  }) =>
      _methodChannel.invokeMethod('addDanmaku', {
        'text': text,
        'color': color,
        'mode': mode,
        'fontSize': fontSize,
        'startPositionMs': startPositionMs,
        'durationMs': durationMs,
        'staticDurationMs': staticDurationMs,
      });

  Future<void> clearDanmaku() => _methodChannel.invokeMethod('clearDanmaku');

  Future<void> dispose() async {
    await _eventSub?.cancel();
    _eventSub = null;
    try {
      await _methodChannel.invokeMethod('dispose');
    } catch (_) {}
  }
}

/// 原生 ExoPlayer 状态快照（事件通道负载）。
class HdrExoEvent {
  const HdrExoEvent({
    required this.state,
    required this.playing,
    required this.positionMs,
    required this.durationMs,
    required this.buffering,
    required this.ended,
    this.videoWidth = 0,
    this.videoHeight = 0,
    this.colorTransfer,
    this.error,
    this.errorMessage,
  });

  final int state;
  final bool playing;
  final int positionMs;
  final int durationMs;
  final bool buffering;
  final bool ended;
  final int videoWidth;
  final int videoHeight;

  /// C.COLOR_TRANSFER_* — ST2084(6)/HLG(7) 表示 HDR 内容。
  final int? colorTransfer;

  final String? error;
  final String? errorMessage;

  Duration get position => Duration(milliseconds: positionMs);
  Duration get duration => Duration(milliseconds: durationMs);

  bool get isHdr =>
      colorTransfer == 6 || colorTransfer == 7; // ST2084 / HLG

  factory HdrExoEvent.fromMap(Map<dynamic, dynamic> m) {
    return HdrExoEvent(
      state: (m['state'] as num?)?.toInt() ?? 0,
      playing: m['playing'] as bool? ?? false,
      positionMs: (m['positionMs'] as num?)?.toInt() ?? 0,
      durationMs: (m['durationMs'] as num?)?.toInt() ?? 0,
      buffering: m['buffering'] as bool? ?? false,
      ended: m['ended'] as bool? ?? false,
      videoWidth: (m['videoWidth'] as num?)?.toInt() ?? 0,
      videoHeight: (m['videoHeight'] as num?)?.toInt() ?? 0,
      colorTransfer: (m['colorTransfer'] as num?)?.toInt(),
      error: m['error'] as String?,
      errorMessage: m['errorMessage'] as String?,
    );
  }

  @override
  String toString() =>
      'HdrExoEvent(state=$state playing=$playing pos=${positionMs}ms '
      'dur=${durationMs}ms buf=$buffering end=$ended '
      'size=${videoWidth}x$videoHeight ct=$colorTransfer err=$error $errorMessage)';
}

/// 可用作 MethodChannel 参数的创建参数（用于 PlatformViewLink 的
/// creationParams，使 surface 重建时可自动重开流）。
Map<String, dynamic> hdrExoCreationParams({
  required String videoUrl,
  String? audioUrl,
  String? referer,
  String? cookie,
  String? userAgent,
  String? title,
  Duration position = Duration.zero,
  double speed = 1.0,
  double? frameRate,
}) {
  return {
    'videoUrl': videoUrl,
    'audioUrl': audioUrl,
    'referer': referer,
    'cookie': cookie,
    'userAgent': userAgent,
    'title': title,
    'positionMs': position.inMilliseconds,
    'speed': speed,
    if (frameRate != null) 'frameRate': frameRate,
    if (kDebugMode) 'debug': true,
  };
}

/// MOD: 解析 B 站 playurl 的 frameRate 字段（如 "16000/672" 或 "120"）为 fps。
/// 解析失败或无意义（<=0）返回 null。
double? parseHdrFrameRate(String? raw) {
  if (raw == null || raw.isEmpty) return null;
  try {
    final double fps;
    if (raw.contains('/')) {
      final parts = raw.split('/');
      final num = double.parse(parts[0].trim());
      final den = double.parse(parts[1].trim());
      if (den <= 0 || num <= 0) return null;
      fps = num / den;
    } else {
      fps = double.parse(raw.trim());
    }
    return fps > 0 ? fps : null;
  } catch (_) {
    return null;
  }
}
