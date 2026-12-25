package com.example.pilinara

import com.example.pilinara.R

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioManager
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import androidx.media3.common.AudioAttributes
import android.view.LayoutInflater
import android.view.SurfaceControl
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import java.util.ArrayList
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StandardMessageCodec
import io.flutter.plugin.platform.PlatformView
import io.flutter.plugin.platform.PlatformViewFactory

/**
 * HDR / Dolby Vision ExoPlayer as a Flutter PlatformView.
 *
 * The video renders straight to a SurfaceView so the system compositor
 * receives a real HDR/DV signal (same verified mechanism as
 * HdrPlayerActivity / Blbl / Just Player), while danmaku, controls and
 * gestures stay in Flutter. Bidirectional sync:
 *
 *  Dart -> Native (MethodChannel "piliplus/hdr_exo_<viewId>"):
 *    open(videoUrl, audioUrl, referer, cookie, userAgent, title,
 *         positionMs, speed, headers)
 *    play / pause / seekTo(positionMs) / setSpeed(speed) /
 *    setVolume(volume) / setMuted(muted) / setResizeMode(mode) /
 *    setFrameRateStrategyOn(on) / dispose
 *
 *  Native -> Dart (EventChannel "piliplus/hdr_exo_events_<viewId>"):
 *    {state, playing, positionMs, durationMs, buffering, ended,
 *     videoWidth, videoHeight, colorTransfer, error, errorMessage}
 *
 * This mirrors the media3 PlatformView bridge proven in DreamPlayer
 * (SurfaceView direct-to-display HDR) plus the Bilibili DASH
 * MergingMediaSource(video+audio) setup validated in HdrPlayerActivity.
 */
class HdrPlayerPlatformViewFactory(
    private val messenger: BinaryMessenger,
) : PlatformViewFactory(StandardMessageCodec.INSTANCE) {
    override fun create(context: Context, viewId: Int, args: Any?): PlatformView {
        return HdrPlayerPlatformView(context, viewId, messenger, args)
    }
}

/**
 * V15-EXP: MediaCodecVideoRenderer that forces BT.2020/PQ to LIMITED range in
 * the decoder's input MediaFormat.
 *
 * Bilibili HDR DASH streams are parsed as Full range on this device, and
 * ColorOS SurfaceFlinger refuses to map `BT2020 + ST2084 + Full range` to HDR.
 * Media3 copies Format.colorInfo into the codec MediaFormat before configure;
 * by rewriting colorRange to LIMITED here, the hardware decoder may output
 * HDR10 with the standard `BT2020_ITU_PQ` dataspace.
 */
@OptIn(UnstableApi::class)
class LimitedRangeMediaCodecVideoRenderer(
    builder: MediaCodecVideoRenderer.Builder,
) : MediaCodecVideoRenderer(builder) {

    protected override fun getMediaFormat(
        format: Format,
        mimeType: String,
        codecMaxValues: MediaCodecVideoRenderer.CodecMaxValues,
        operatingRate: Float,
        setNoPostProcess: Boolean,
        tunnelingAudioSessionId: Int,
    ): MediaFormat {
        val colorInfo = format.colorInfo
        val newFormat = if (colorInfo != null && colorInfo.colorRange != C.COLOR_RANGE_LIMITED) {
            val limited = colorInfo.buildUpon().setColorRange(C.COLOR_RANGE_LIMITED).build()
            format.buildUpon().setColorInfo(limited).build()
        } else {
            format
        }
        return super.getMediaFormat(
            newFormat,
            mimeType,
            codecMaxValues,
            operatingRate,
            setNoPostProcess,
            tunnelingAudioSessionId,
        )
    }
}

/**
 * RenderersFactory that installs [LimitedRangeMediaCodecVideoRenderer] as the
 * primary video renderer. Other renderers (audio/text/metadata) are still built
 * by the base DefaultRenderersFactory in createRenderers().
 */
@OptIn(UnstableApi::class)
class HdrRenderersFactory(context: Context) : DefaultRenderersFactory(context) {

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        val builder = MediaCodecVideoRenderer.Builder(context)
            .setCodecAdapterFactory(getCodecAdapterFactory())
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
            .setEnableDecoderFallback(enableDecoderFallback)
            .setEventHandler(eventHandler)
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(50)
        out.add(LimitedRangeMediaCodecVideoRenderer(builder))
    }
}

data class NativeDanmakuItem(
    val text: String,
    val color: Int,
    val mode: Int,
    val textSize: Float,
    val startPositionMs: Long,
    val durationMs: Long,
    val staticDurationMs: Long = 4000L,
    var track: Int = -1,
)

data class NativeDanmakuConfig(
    var fontSizeScale: Float = 1f,
    var area: Float = 1f,
    var opacity: Float = 1f,
    var strokeWidth: Float = 0f,
)

/**
 * Native danmaku overlay drawn inside the PlatformView, directly above the
 * ExoPlayer SurfaceView. This bypasses Flutter's Hybrid Composition overlay
 * surface, which is unreliable on the user's ColorOS device (the overlay view
 * exists but its content is not rendered).
 */
class NativeDanmakuOverlayView(context: Context) : View(context) {

    private val items = mutableListOf<NativeDanmakuItem>()
    private var player: Player? = null
    private var nextTrack = 0
    private var config = NativeDanmakuConfig()

    fun attachPlayer(p: Player?) {
        player = p
        postInvalidateOnAnimation()
    }

    fun setConfig(cfg: NativeDanmakuConfig) {
        config = cfg
        postInvalidateOnAnimation()
    }

    fun addItem(item: NativeDanmakuItem) {
        val density = resources.displayMetrics.density
        val lineHeight = item.textSize * config.fontSizeScale * density * 1.2f
        val maxTracks = ((height * config.area) / lineHeight).toInt().coerceAtLeast(1)
        if (item.track < 0) {
            item.track = nextTrack++ % maxTracks
        }
        items.add(item)
        postInvalidateOnAnimation()
    }

    fun clear() {
        items.clear()
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val p = player ?: return
        val pos = p.currentPosition
        val density = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        val iterator = items.iterator()
        var anyAlive = false

        while (iterator.hasNext()) {
            val item = iterator.next()
            val elapsed = pos - item.startPositionMs
            if (elapsed < 0) continue

            val textSizePx = item.textSize * config.fontSizeScale * density
            paint.textSize = textSizePx
            val baseColor = Color.rgb(
                (item.color shr 16) and 0xFF,
                (item.color shr 8) and 0xFF,
                item.color and 0xFF,
            )
            paint.color = baseColor
            paint.alpha = (config.opacity * 255).toInt().coerceIn(0, 255)
            val textWidth = paint.measureText(item.text)
            val lineHeight = textSizePx * 1.2f
            val maxTracks = ((h * config.area) / lineHeight).toInt().coerceAtLeast(1)
            val track = item.track % maxTracks

            fun drawText(x: Float, y: Float) {
                if (config.strokeWidth > 0f) {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = config.strokeWidth * density
                    paint.color = Color.BLACK
                    canvas.drawText(item.text, x, y, paint)
                    paint.style = Paint.Style.FILL
                    paint.color = baseColor
                    paint.alpha = (config.opacity * 255).toInt().coerceIn(0, 255)
                }
                canvas.drawText(item.text, x, y, paint)
            }

            when (item.mode) {
                4 -> { // bottom
                    val x = (w - textWidth) / 2f
                    val y = h - 8f - (maxTracks - track) * lineHeight
                    drawText(x, y)
                    if (elapsed > item.staticDurationMs) iterator.remove() else anyAlive = true
                }
                5 -> { // top
                    val x = (w - textWidth) / 2f
                    val y = 8f + track * lineHeight + textSizePx
                    drawText(x, y)
                    if (elapsed > item.staticDurationMs) iterator.remove() else anyAlive = true
                }
                else -> { // scroll (1,2,3,6)
                    val duration = if (item.durationMs > 0) item.durationMs else 8000L
                    val progress = (elapsed.toFloat() / duration).coerceIn(0f, 1f)
                    val x = w - progress * (w + textWidth)
                    val y = 8f + track * lineHeight + textSizePx
                    drawText(x, y)
                    if (x + textWidth < 0) iterator.remove() else anyAlive = true
                }
            }
        }

        if (anyAlive) {
            postInvalidateOnAnimation()
        }
    }
}

@OptIn(UnstableApi::class)
class HdrPlayerPlatformView(
    private val context: Context,
    private val viewId: Int,
    messenger: BinaryMessenger,
    args: Any?,
) : PlatformView {

    // V5-EXP: surface type comes from XML layout (hdr_exo_player_view.xml).
    // surface_type="texture_view" -> video participates in Flutter composition,
    // so danmaku/controls stay visible (HDR pass-through is lost, SDR output);
    // surface_type="surface_view" -> true surface pass-through (HDR-capable)
    // but the SurfaceView draws OVER all Flutter content (danmaku hidden).
    private val playerView: PlayerView =
        LayoutInflater.from(context).inflate(R.layout.hdr_exo_player_view, null) as PlayerView

    /// Native danmaku overlay sits above the video SurfaceView inside this
    /// PlatformView, so it is visible without relying on Flutter overlay
    /// surfaces.
    private val danmakuOverlay = NativeDanmakuOverlayView(context)
    private val rootView = FrameLayout(context).apply {
        addView(
            playerView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        addView(
            danmakuOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
    }

    /// V16: 使用默认解码器顺序（优先高通硬解 c2.qti.hevc.decoder）。
    /// 纯 Hybrid Composition 已经让 SurfaceView 独立 Surface 直通，
    /// 不再需要为了绕 Virtual Display 而强制 AOSP 软解。
    private val mediaCodecSelector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
        val decoderInfos = MediaCodecSelector.DEFAULT.getDecoderInfos(
            mimeType,
            requiresSecureDecoder,
            requiresTunnelingDecoder,
        )
        if (mimeType.startsWith("video/")) {
            log("codecSelector mime=$mimeType secure=$requiresSecureDecoder tunneling=$requiresTunnelingDecoder -> " +
                decoderInfos.joinToString(", ") { it.name })
        }
        // V33-EXP: Dolby Atmos (E-AC3-JOC) on ColorOS/OnePlus can fail with the
        // c2.dolby.eac3.decoder (silent/endless re-init). Following DreamPlayer's
        // verified open-source fix: skip any "dolby" audio decoder and let the
        // AOSP software E-AC3 decoder handle it, which produces a stable
        // AudioTrack with normal volume/quality.
        if (mimeType == MimeTypes.AUDIO_E_AC3 || mimeType == MimeTypes.AUDIO_E_AC3_JOC) {
            val filtered = decoderInfos.filterNot { it.name.contains("dolby", ignoreCase = true) }
            log("codecSelector audio $mimeType -> " + decoderInfos.joinToString(", ") { it.name } +
                " | filtered=" + filtered.joinToString(", ") { it.name })
            return@MediaCodecSelector filtered
        }
        decoderInfos
    }

    private val handler = Handler(Looper.getMainLooper())
    private var dlbRequestSeq = 0
    private var positionTicker: Runnable? = null
    private var sink: EventChannel.EventSink? = null

    private val methodChannel = MethodChannel(messenger, "piliplus/hdr_exo_$viewId")
    private val eventChannel = EventChannel(messenger, "piliplus/hdr_exo_events_$viewId")

    private var player: ExoPlayer? = null
    private var frameRateStrategyOn = false

    // MOD-FPS-HB (2026-11-05 取证结论): >60fps 内容需要心跳式重投。
    // 证据：postOpen 投票成功后无任何重投点；Oplus 仲裁器在无新鲜票时
    // 于 UI层60 与 残留票120 间每秒横跳（render 采样 154s@60 vs 71s@120）。
    // 策略：仅在 isPlaying 时由 position ticker 每 2s 补投一次（不放开
    // 全帧率投票、不改 ONLY_IF_SEAMLESS，避开 §9 三条红线）。
    private val fpsVoteAfterSeek = Runnable { applyContentFrameRate() }

    // MOD: 内容帧率（fps，来自 B 站 playurl frameRate 字段）。>60 时向系统投票
    // 切换屏幕刷新率（120fps HDR 视频跟随）。
    private var contentFrameRate = 0f

    // MOD: 若通过 preferredDisplayModeId 强制了显示模式，记录原值以便退出时还原。
    private var originalPreferredModeId = 0

    // Keep open args so `open` can be re-applied if the surface is re-created.
    private var pendingOpen: Map<String, Any?>? = null

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) = emit()
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePositionTicker()
            emit()
        }
        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
            emit()
            // MOD: 首帧尺寸就绪后补投票（surface 此时已存在）
            applyContentFrameRate()
        }
        override fun onTracksChanged(tracks: Tracks) = emit()
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) = emit()
        override fun onPlayerError(error: PlaybackException) {
            emit(errorCodeName = error.errorCodeName, errorMessage = error.message)
        }
    }

    init {
        methodChannel.setMethodCallHandler { call: MethodCall, result: MethodChannel.Result ->
            when (call.method) {
                "open" -> {
                    val map = HashMap<String, Any?>()
                    map["videoUrl"] = call.argument<String>("videoUrl")
                    map["audioUrl"] = call.argument<String>("audioUrl")
                    map["referer"] = call.argument<String>("referer")
                    map["cookie"] = call.argument<String>("cookie")
                    map["userAgent"] = call.argument<String>("userAgent")
                    map["title"] = call.argument<String>("title")
                    map["positionMs"] = call.argument<Number>("positionMs")?.toLong() ?: 0L
                    map["speed"] = call.argument<Number>("speed")?.toFloat() ?: 1.0f
                    map["frameRate"] = call.argument<Number>("frameRate")?.toFloat() ?: 0f
                    pendingOpen = map
                    openPlayer(map)
                    result.success(null)
                }
                "play" -> {
                    player?.play()
                    result.success(null)
                }
                "pause" -> {
                    player?.pause()
                    result.success(null)
                }
                "seekTo" -> {
                    val ms = call.argument<Number>("positionMs")?.toLong() ?: 0L
                    player?.seekTo(ms)
                    // MOD-FPS-HB: seek 后 surface 票会被系统清掉（2026-11-05 现场取证：
                    // 01:20:48 投过 120 后全场再无 FPS 日志，01:20:59 起掉 60 占大头）。
                    // 起播稳定后补投一次。
                    handler.removeCallbacks(fpsVoteAfterSeek)
                    handler.postDelayed(fpsVoteAfterSeek, 2000)
                    result.success(null)
                }
                "setSpeed" -> {
                    val speed = call.argument<Number>("speed")?.toFloat() ?: 1.0f
                    player?.setPlaybackSpeed(speed)
                    result.success(null)
                }
                "setVolume" -> {
                    val volume = call.argument<Number>("volume")?.toFloat() ?: 1f
                    player?.volume = volume.coerceIn(0f, 1f)
                    result.success(null)
                }
                "setMuted" -> {
                    val muted = call.argument<Boolean>("muted") ?: false
                    player?.volume = if (muted) 0f else 1f
                    result.success(null)
                }
                "setResizeMode" -> {
                    applyResizeMode(call.argument<Number>("mode")?.toInt() ?: 0)
                    result.success(null)
                }
                "setFrameRateStrategyOn" -> {
                    frameRateStrategyOn = call.argument<Boolean>("on") ?: false
                    result.success(null)
                }
                "setDanmakuConfig" -> {
                    danmakuOverlay.setConfig(
                        NativeDanmakuConfig(
                            fontSizeScale = call.argument<Number>("fontSizeScale")?.toFloat() ?: 1f,
                            area = call.argument<Number>("area")?.toFloat() ?: 1f,
                            opacity = call.argument<Number>("opacity")?.toFloat() ?: 1f,
                            strokeWidth = call.argument<Number>("strokeWidth")?.toFloat() ?: 0f,
                        )
                    )
                    result.success(null)
                }
                "addDanmaku" -> {
                    val text = call.argument<String>("text") ?: ""
                    val color = call.argument<Number>("color")?.toInt() ?: 0xFFFFFF
                    val mode = call.argument<Number>("mode")?.toInt() ?: 1
                    val fontSize = call.argument<Number>("fontSize")?.toFloat() ?: 25f
                    val startMs = call.argument<Number>("startPositionMs")?.toLong() ?: 0L
                    val durationMs = call.argument<Number>("durationMs")?.toLong() ?: 8000L
                    val staticDurationMs = call.argument<Number>("staticDurationMs")?.toLong() ?: 4000L
                    danmakuOverlay.addItem(
                        NativeDanmakuItem(
                            text = text,
                            color = color,
                            mode = mode,
                            textSize = fontSize,
                            startPositionMs = startMs,
                            durationMs = durationMs,
                            staticDurationMs = staticDurationMs,
                        )
                    )
                    result.success(null)
                }
                "clearDanmaku" -> {
                    danmakuOverlay.clear()
                    result.success(null)
                }
                "dispose" -> {
                    stopPositionTicker()
                    restoreDisplayMode()
                    result.success(null)
                }
                else -> result.notImplemented()
            }
        }

        eventChannel.setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                sink = events
                emit()
                updatePositionTicker()
            }

            override fun onCancel(arguments: Any?) {
                sink = null
                stopPositionTicker()
            }
        })

        // Creation args may carry the stream (Flutter passes them through).
        // NOTE: we do NOT open here — the Dart side calls open() via
        // attachHdrEngine right after onPlatformViewCreated, so opening twice
        // would release/rebuild the player while the surface is coming up
        // (black frame + stuck states). Args are only kept for reference.
        (args as? Map<*, *>)?.let { initArgs ->
            val url = initArgs["videoUrl"] as? String
            if (!url.isNullOrEmpty()) {
                val map = HashMap<String, Any?>()
                map["videoUrl"] = url
                map["audioUrl"] = initArgs["audioUrl"] as? String
                map["referer"] = initArgs["referer"] as? String
                map["cookie"] = initArgs["cookie"] as? String
                map["userAgent"] = initArgs["userAgent"] as? String
                map["title"] = initArgs["title"] as? String
                map["positionMs"] = (initArgs["positionMs"] as? Number)?.toLong() ?: 0L
                map["speed"] = (initArgs["speed"] as? Number)?.toFloat() ?: 1.0f
                map["frameRate"] = (initArgs["frameRate"] as? Number)?.toFloat() ?: 0f
                pendingOpen = map
                log("created viewId=$viewId, creationParams carry url (deferred open)")
            }
        }
        // V9-EXP: switch the window to HDR color mode as early as possible
        // (before open/prepare) so the SurfaceView layer is created while the
        // window is already HDR-capable.
        setWindowHdrMode()
        log("PlatformView created viewId=$viewId")
    }

    private fun log(msg: String) {
        android.util.Log.d("HdrExo", msg)
    }

    /// V9-EXP: switch the window to HDR color mode so the SurfaceFlinger/
    /// CompositionEngine recognizes the BT2020/PQ dataspace instead of
    /// mapping it to the default (SDR) color mode.
    private fun setWindowHdrMode() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                var act = context
                while (act is android.content.ContextWrapper) {
                    if (act is android.app.Activity) break
                    act = act.baseContext
                }
                if (act is android.app.Activity) {
                    val win = act.window
                    val before = win.colorMode
                    win.setColorMode(android.content.pm.ActivityInfo.COLOR_MODE_HDR)
                    log("V9-EXP: setWindowColorMode HDR (was " + before + ") -> " + win.colorMode)
                } else {
                    log("V9-EXP: no activity found from context " + context.javaClass.simpleName)
                }
            } else {
                log("V9-EXP: SDK < 34, cannot set COLOR_MODE_HDR")
            }
        } catch (e: Exception) {
            log("V9-EXP: setWindowHdrMode failed: " + e.message)
        }
    }

    /// MOD: 向系统投票切换屏幕刷新率以匹配内容帧率（120fps HDR 等）。
    /// 两级手段：
    ///  1. Surface.setFrameRate(FIXED_SOURCE + CHANGE_FRAME_RATE_ALWAYS)；
    ///  2. preferredDisplayModeId 直选显示模式 — 部分 ROM 不理 surface 投票时兜底。
    /// 仅对 >60fps 的内容生效；退出（dispose）时还原显示模式。
    private fun applyContentFrameRate() {
        val fps = contentFrameRate
        if (fps <= 60f) return
        try {
            val sv = findVideoSurfaceView(playerView)
            if (sv == null) {
                log("FPS: video SurfaceView not found yet")
                return
            }
            if (sv.holder.surface == null) {
                log("FPS: surface not ready yet")
                return
            }
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                sv.holder.surface.setFrameRate(
                    fps,
                    android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    android.view.Surface.CHANGE_FRAME_RATE_ALWAYS,
                )
                log("FPS: Surface.setFrameRate $fps ALWAYS")
            } else if (android.os.Build.VERSION.SDK_INT >= 30) {
                sv.holder.surface.setFrameRate(
                    fps,
                    android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                )
                log("FPS: Surface.setFrameRate $fps")
            }
        } catch (e: Exception) {
            log("FPS: setFrameRate failed: " + e.message)
        }
        forceDisplayMode(fps)
    }

    /// MOD: 兜底——直接把 Activity 窗口的 preferredDisplayModeId 钉到
    /// 分辨率相同且刷新率 >= 内容帧率的最小模式（找不到则取最高刷新率模式）。
    private fun forceDisplayMode(fps: Float) {
        try {
            val act = findActivity() ?: return
            val wm = act.getSystemService(android.content.Context.WINDOW_SERVICE)
                as android.view.WindowManager
            val display = wm.defaultDisplay ?: return
            val current = display.mode
            val candidates = display.supportedModes.filter {
                it.physicalWidth == current.physicalWidth &&
                    it.physicalHeight == current.physicalHeight
            }
            if (candidates.isEmpty()) return
            val target = candidates
                .filter { it.refreshRate >= fps - 0.5f }
                .minByOrNull { it.refreshRate }
                ?: candidates.maxByOrNull { it.refreshRate }
            if (target == null || target.modeId == current.modeId) {
                log("FPS: mode already ${current.refreshRate}Hz")
                return
            }
            val attrs = act.window.attributes
            if (originalPreferredModeId == 0) {
                originalPreferredModeId = attrs.preferredDisplayModeId
            }
            if (attrs.preferredDisplayModeId == target.modeId) return
            attrs.preferredDisplayModeId = target.modeId
            act.window.attributes = attrs
            log("FPS: preferredDisplayModeId -> " + target.modeId +
                " @" + target.refreshRate + "Hz (content " + fps + "fps)")
        } catch (e: Exception) {
            log("FPS: forceDisplayMode failed: " + e.message)
        }
    }

    /// MOD: 还原 preferredDisplayModeId（退出 HDR 播放器时调用）。
    private fun restoreDisplayMode() {
        val saved = originalPreferredModeId
        originalPreferredModeId = 0
        if (saved == 0) return
        try {
            val act = findActivity() ?: return
            val attrs = act.window.attributes
            attrs.preferredDisplayModeId = saved
            act.window.attributes = attrs
            log("FPS: restored preferredDisplayModeId")
        } catch (e: Exception) {
            log("FPS: restoreDisplayMode failed: " + e.message)
        }
    }

    private fun findActivity(): android.app.Activity? {
        var act = context
        while (act is android.content.ContextWrapper) {
            if (act is android.app.Activity) return act
            act = act.baseContext
        }
        return null
    }

    /// V18-EXP: bring the Flutter surface above the video SurfaceView so
    /// Flutter-rendered danmaku/UI can overlay the HDR video. The video
    /// SurfaceView remains a direct HDR layer underneath; Flutter's surface is
    /// transparent except for UI content.
    private fun bringFlutterSurfaceToTop() {
        try {
            var act = context
            while (act is android.content.ContextWrapper) {
                if (act is android.app.Activity) break
                act = act.baseContext
            }
            if (act !is android.app.Activity) {
                log("V18-EXP: no activity found from context " + context.javaClass.simpleName)
                return
            }
            val flutterRender = findFlutterRenderView(act.window.decorView)
            if (flutterRender != null) {
                if (flutterRender is SurfaceView) {
                    flutterRender.setZOrderOnTop(true)
                } else {
                    flutterRender.bringToFront()
                    flutterRender.parent?.requestLayout()
                }
                log("V18-EXP: FlutterRenderView " + flutterRender.javaClass.simpleName + " brought to top")
                return
            }

            // Release builds obfuscate Flutter class names, so fall back to the
            // known hierarchy: android.R.id.content -> FlutterView(FrameLayout)
            // -> render surface (first child).
            // NOTE: this is the stable v21 behavior. It does not fully solve
            // danmaku visibility, but it does not break Flutter rendering.
            val content = act.findViewById<android.view.ViewGroup>(android.R.id.content)
            val flutterView = content?.getChildAt(0) as? android.view.ViewGroup
            if (flutterView != null && flutterView.childCount > 0) {
                val render = flutterView.getChildAt(0)
                render.bringToFront()
                flutterView.requestLayout()
                log("V21-EXP: FlutterView " + flutterView.javaClass.simpleName +
                    " child[0] " + render.javaClass.simpleName + " brought to top")
            } else {
                log("V18-EXP: FlutterRenderView not found, decor tree:")
                dumpDecorTree(act.window.decorView, 0, 3)
            }
        } catch (e: Exception) {
            log("V18-EXP: bringFlutterSurfaceToTop failed: " + e.message)
        }
    }

    private fun dumpDecorTree(view: View, depth: Int, maxDepth: Int) {
        if (depth > maxDepth) return
        val pad = "  ".repeat(depth)
        log("decorTree " + pad + view.javaClass.simpleName +
            " " + view.width + "x" + view.height +
            " vis=" + view.visibility)
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                dumpDecorTree(view.getChildAt(i), depth + 1, maxDepth)
            }
        }
    }

    /// V25-DIAG: read-only dump of FlutterView children. Does NOT change any
    /// view/layout state. This tells us whether Hybrid Composition has created
    /// a FlutterImageView and/or PlatformOverlayView for the HDR SurfaceView.
    private fun dumpFlutterViewHierarchy() {
        try {
            var act = context
            while (act is android.content.ContextWrapper) {
                if (act is android.app.Activity) break
                act = act.baseContext
            }
            if (act !is android.app.Activity) {
                log("V25-DIAG: no activity found")
                return
            }
            val content = act.findViewById<android.view.ViewGroup>(android.R.id.content)
            val flutterView = content?.getChildAt(0) as? android.view.ViewGroup
            if (flutterView == null) {
                log("V25-DIAG: FlutterView not found")
                return
            }
            log("V25-DIAG: FlutterView " + flutterView.javaClass.simpleName +
                " childCount=" + flutterView.childCount)
            for (i in 0 until flutterView.childCount) {
                val child = flutterView.getChildAt(i)
                val type = buildString {
                    if (child is SurfaceView) append("SurfaceView")
                    else if (child is android.view.ViewGroup) append("ViewGroup")
                    else append("View")
                }
                val vis = when (child.visibility) {
                    android.view.View.VISIBLE -> "visible"
                    android.view.View.INVISIBLE -> "invisible"
                    else -> "gone"
                }
                log("V25-DIAG:   child[$i] " + child.javaClass.simpleName +
                    " type=" + type + " " + child.width + "x" + child.height +
                    " vis=" + vis)
            }
        } catch (e: Exception) {
            log("V25-DIAG: dumpFlutterViewHierarchy failed: " + e.message)
        }
    }

    private fun findFlutterRenderView(view: View): View? {
        val name = view.javaClass.name
        if (name.contains("FlutterImageView") || name.contains("FlutterSurfaceView")) {
            return view
        }
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                findFlutterRenderView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    /// Reset the window to the default color mode when leaving HDR playback.
    /// Without this, the window stays in COLOR_MODE_HDR after an HDR session
    /// and subsequent SDR videos are rendered in an HDR-mode window, which can
    /// look over-bright/washed out ("SDR 也被提亮").
    private fun resetWindowHdrMode() {
        try {
            if (android.os.Build.VERSION.SDK_INT < 34) return
            var act = context
            while (act is android.content.ContextWrapper) {
                if (act is android.app.Activity) break
                act = act.baseContext
            }
            if (act is android.app.Activity) {
                val win = act.window
                val before = win.colorMode
                if (before != android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT) {
                    win.setColorMode(android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT)
                    log("V11-EXP: resetWindowColorMode DEFAULT (was " + before + ") -> " + win.colorMode)
                }
            }
        } catch (e: Exception) {
            log("V11-EXP: resetWindowHdrMode failed: " + e.message)
        }
    }

    /// V10-EXP: override the video SurfaceView's SurfaceFlinger dataspace to
    /// HAL_DATASPACE_BT2020_ITU_PQ (BT.2020 + SMPTE 2084 + LIMITED range).
    ///
    /// The decoder on this device reports Full range
    /// (ColorInfo.colorRange == C.COLOR_RANGE_FULL), which CompositionEngine
    /// maps as "unknown (BT2020 SMPTE 2084 Full range) -> default color mode"
    /// i.e. SDR. HDR10 is standardized as limited range and DreamPlayer's
    /// verified layer shows `dataspace=BT2020_ITU_PQ`, so we re-tag the layer
    /// with the ITU_PQ dataspace that SurfaceFlinger recognizes.
    private fun forceHdrDataSpace() {
        try {
            if (android.os.Build.VERSION.SDK_INT < 34) {
                log("V10-EXP: SDK < 34, skip SurfaceControl.setDataSpace")
                return
            }
            val transfer = player?.videoFormat?.colorInfo?.colorTransfer
            if (transfer != C.COLOR_TRANSFER_ST2084 && transfer != C.COLOR_TRANSFER_HLG) {
                log("V10-EXP: skip setDataSpace for non-HDR transfer=$transfer")
                return
            }
            val surfaceView = findVideoSurfaceView(playerView)
            if (surfaceView == null) {
                log("V10-EXP: video SurfaceView not found")
                return
            }
            val surfaceControl = surfaceView.surfaceControl
            if (surfaceControl == null) {
                log("V10-EXP: surfaceControl is null (view attached=" +
                    surfaceView.isAttachedToWindow + ")")
                return
            }
            // STANDARD_BT2020 | TRANSFER_ST2084 | RANGE_LIMITED
            val bt2020ItuPq = 298188800
            val tx = SurfaceControl.Transaction()
            tx.setDataSpace(surfaceControl, bt2020ItuPq)
            tx.apply()
            log("V10-EXP: setDataSpace BT2020_ITU_PQ applied to " +
                surfaceView.width + "x" + surfaceView.height + " surface")
        } catch (e: Exception) {
            log("V10-EXP: setDataSpace failed: " + e.javaClass.simpleName + ": " + e.message)
        }
    }

    private fun findVideoSurfaceView(view: View): SurfaceView? {
        if (view is SurfaceView) return view
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                findVideoSurfaceView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    /// DIAG: 打印视图树（找 SurfaceView/TextureView 及其 z-order）。
    private fun dumpViewTree(view: View, depth: Int = 0) {
        val pad = "  ".repeat(depth)
        val info = when (view) {
            is android.view.SurfaceView ->
                "SurfaceView vis=" + view.visibility
            is android.view.TextureView ->
                "TextureView vis=" + view.visibility
            else -> view.javaClass.simpleName
        }
        log("viewTree " + pad + info + " " + view.width + "x" + view.height +
            " attached=" + view.isAttachedToWindow)
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) dumpViewTree(view.getChildAt(i), depth + 1)
        }
    }

    private fun openPlayer(map: Map<String, Any?>) {
        val videoUrl = map["videoUrl"] as? String ?: return
        val audioUrl = map["audioUrl"] as? String
        val seq = ++dlbRequestSeq
        val preparer = DlbAudioHook.preparer
        if (audioUrl == null || !audioUrl.startsWith("http") || preparer == null) {
            if (preparer == null && audioUrl != null) {
                // 发布版不带 DLB 实现：保留原始音轨，听感与官方 App 可能不同。
                log("DLB: no preparer installed; ${DlbAudioHook.OFFICIAL_AUDIO_NOTE}")
            }
            openPlayerResolved(map, null)
            return
        }
        log("DLB: optional preparer found; scheduling audio pre-decode for " + audioUrl.take(100))
        Thread({
            val wav = try {
                preparer.prepare(DlbAudioHook.Request(videoUrl, audioUrl, context.cacheDir))
            } catch (t: Throwable) {
                log("DLB prepare exception: ${t.javaClass.simpleName}: ${t.message}")
                null
            }
            handler.post {
                if (seq != dlbRequestSeq) {
                    log("DLB open result dropped (stale seq=$seq)")
                    return@post
                }
                openPlayerResolved(
                    map,
                    wav?.takeIf { it.isFile }?.let { Uri.fromFile(it) },
                )
            }
        }, "dlb-hook-$seq").start()
    }

    private fun openPlayerResolved(map: Map<String, Any?>, localAudioUri: Uri?) {
        val videoUrl = map["videoUrl"] as? String ?: return
        val audioUrl = map["audioUrl"] as? String
        val referer = map["referer"] as? String
        val cookie = map["cookie"] as? String
        val ua = map["userAgent"] as? String
        val title = map["title"] as? String
        val startMs = (map["positionMs"] as? Long) ?: 0L
        val speed = (map["speed"] as? Float) ?: 1.0f
        // MOD: 内容帧率（fps）——对所有帧率精确投票匹配刷新率
        contentFrameRate = (map["frameRate"] as? Float) ?: 0f
        log("openPlayerResolved localAudio=" + (localAudioUri?.toString() ?: "none"))

        // Same data path HdrPlayerActivity validated:
        // DASH video+audio aligned via MergingMediaSource, Referer/Cookie
        // headers, FFmpeg software fallback for E-AC3/Atmos, frame-rate
        // switching off for HDR surface protection.
        log("openPlayer url=" + videoUrl?.take(120) + " audio=" + audioUrl?.take(60) + " pos=" + startMs + "ms")
        setWindowHdrMode()

        val dataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(ua ?: "Mozilla/5.0")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(15000)
            .apply {
                if (referer != null) {
                    setDefaultRequestProperties(
                        mapOf(
                            "Referer" to referer,
                            if (cookie != null) "Cookie" to cookie else "X" to "x",
                        )
                    )
                } else if (cookie != null) {
                    setDefaultRequestProperties(mapOf("Cookie" to cookie))
                }
            }

        val videoItem = MediaItem.Builder()
            .setUri(videoUrl)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
            .build()

        val mediaSourceFactory =
            DefaultMediaSourceFactory(DefaultDataSource.Factory(context, dataSourceFactory))
        val source = if (audioUrl != null) {
            val audioItem = MediaItem.Builder()
                .setUri(localAudioUri ?: Uri.parse(audioUrl))
                .build()
            MergingMediaSource(
                true,
                true,
                mediaSourceFactory.createMediaSource(videoItem),
                mediaSourceFactory.createMediaSource(audioItem),
            )
        } else {
            mediaSourceFactory.createMediaSource(videoItem)
        }

        val renderersFactory = HdrRenderersFactory(context)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(
                if (localAudioUri != null) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
                else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            )
            .setMediaCodecSelector(mediaCodecSelector)

        val builder = ExoPlayer.Builder(context, renderersFactory)
        // V29-EXP: allow frame rate switching (120fps HDR) from the start.
        builder.setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)

        // V30-EXP: make ExoPlayer behave like a standard media player for the
        // system audio chain. This helps system volume/equalizer apply to HDR
        // playback, matching the mpv path.
        // handleAudioFocus=false: the app already manages focus via
        // AudioSessionHandler; letting ExoPlayer also request focus conflicts
        // with the paused mpv and can freeze HDR playback.
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        builder.setAudioAttributes(audioAttributes, false)

        val newPlayer = builder.build()

        // Use a stable generated audio session id so system audio effects /
        // equalizer can attach to this player session.
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            newPlayer.setAudioSessionId(am.generateAudioSessionId())
        } catch (_: Exception) {
        }

        player?.release()
        player = newPlayer
        playerView.player = newPlayer
        danmakuOverlay.attachPlayer(newPlayer)

        newPlayer.addListener(listener)
        newPlayer.setMediaSource(source)
        newPlayer.prepare()
        newPlayer.playWhenReady = true
        newPlayer.setPlaybackSpeed(speed)
        if (startMs > 0) newPlayer.seekTo(startMs)
        emit()


        // Diagnostic: confirm the surface & view are actually attached/sized
        // (black-frame debugging). HC platform views attach asynchronously.
        handler.postDelayed({
            val w = playerView.width
            val h = playerView.height
            val vf = newPlayer.videoFormat
            val ct = vf?.colorInfo?.colorTransfer
            log("postOpen view=" + w + "x" + h + " attached=" + playerView.isAttachedToWindow +
                " state=" + newPlayer.playbackState + " playing=" + newPlayer.isPlaying +
                " size=" + newPlayer.videoSize.width + "x" + newPlayer.videoSize.height +
                " codec=" + vf?.codecs + " ct=" + ct +
                " cs=" + vf?.colorInfo?.colorSpace +
                " range=" + vf?.colorInfo?.colorRange +
                " hdrStatic=" + (vf?.colorInfo?.hdrStaticInfo?.size ?: 0) +
                " (ct 6=ST2084 7=HLG, cs 6=BT2020, range 1=limited 2=full)" +
                " wd=" + vf?.width + " hd=" + vf?.height)
            dumpViewTree(playerView)
            forceHdrDataSpace()
            // V28: 120fps HDR 视频允许切换屏幕刷新率；低帧率仍保持 OFF 保护 HDR。
            // MOD: 优先用 Dart 侧传入的内容帧率；缺省时回退容器自解析值。
            if (contentFrameRate <= 60f) {
                val frameRate = vf?.frameRate ?: 0f
                if (frameRate > 60f) {
                    contentFrameRate = frameRate
                    log("V28: adopt container frameRate " + frameRate)
                }
            }
            applyContentFrameRate()
            dumpFlutterViewHierarchy()
        }, 1500)
        // Re-apply after the first frames have definitely been queued; on some
        // devices SurfaceFlinger re-evaluates the layer dataspace at buffer
        // queue time and overwrites the early transaction.
        handler.postDelayed({
            forceHdrDataSpace()
        }, 3000)
    }

    private fun updatePositionTicker() {
        val p = player ?: return
        if (sink == null) return
        if (p.isPlaying && positionTicker == null) {
            positionTicker = object : Runnable {
                private var tick = 0
                override fun run() {
                    emit()
                    // MOD-FPS-HB: 播放中每 ~4s（16×250ms）重投一次内容帧率票，
                    // 对抗 ROM 仲裁器清票导致的 120→60 漂移（取证结论，见上）。
                    if (++tick % 16 == 0) applyContentFrameRate()
                    if (p.isPlaying) {
                        handler.postDelayed(this, 250)
                    }
                }
            }
            handler.postDelayed(positionTicker!!, 250)
        } else if (!p.isPlaying) {
            stopPositionTicker()
        }
    }

    private fun stopPositionTicker() {
        positionTicker?.let { handler.removeCallbacks(it) }
        positionTicker = null
    }

    private fun applyResizeMode(mode: Int) {
        playerView.resizeMode = when (mode) {
            1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM      // crop
            2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL      // stretch
            3 -> AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH
            4 -> AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT    // contain
        }
    }

    private fun emit(
        errorCodeName: String? = null,
        errorMessage: String? = null,
    ) {
        val s = sink ?: return
        val p = player ?: return
        val videoFormat = p.videoFormat
        val videoSize = p.videoSize
        val state = p.playbackState

        val map = HashMap<String, Any?>()
        map["state"] = state
        map["playing"] = p.isPlaying
        map["positionMs"] = p.currentPosition
        map["durationMs"] = if (p.duration == C.TIME_UNSET) 0L else p.duration
        map["buffering"] = state == Player.STATE_BUFFERING
        map["ended"] = state == Player.STATE_ENDED
        map["videoWidth"] = videoSize.width
        map["videoHeight"] = videoSize.height
        // C.COLOR_TRANSFER_HLG / ST2084 identify HDR content.
        map["colorTransfer"] = videoFormat?.colorInfo?.colorTransfer
        map["error"] = errorCodeName
        map["errorMessage"] = errorMessage
        s.success(map)
    }

    override fun getView(): View = rootView

    override fun dispose() {
        log("dispose viewId=$viewId")
        dlbRequestSeq++
        stopPositionTicker()
        handler.removeCallbacks(fpsVoteAfterSeek)
        resetWindowHdrMode()
        player?.removeListener(listener)
        player?.release()
        player = null
        playerView.player = null
        danmakuOverlay.attachPlayer(null)
        danmakuOverlay.clear()
        methodChannel.setMethodCallHandler(null)
        eventChannel.setStreamHandler(null)
    }
}
