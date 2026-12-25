package com.example.pilinara

import java.io.File

/**
 * Optional DLB (Dolby Atmos) audio pre-decode hook.
 *
 * This public HDR release ships **no DLB decoder implementation**. Without an
 * installed [Preparer], the HDR engine feeds the original E-AC3/JOC stream to
 * media3 + FFmpeg. Bilibili's official app renders Dolby Atmos with its own
 * decoder / DAP tuning, so the two can sound different (especially bass and
 * surround imaging).
 *
 * A private build may install a preparation step here without changing the
 * HDR engine:
 *   - return a local audio file (recommended: s16 stereo 48 kHz WAV) to use
 *     it as the audio source and disable media3's FFmpeg extension renderer,
 *   - return null to fall back to the original network audio track.
 *
 * [Preparer.prepare] runs on a worker thread and may block while downloading
 * or decoding; results from stale open requests are dropped.
 */
object DlbAudioHook {
    data class Request(
        val videoUrl: String,
        val audioUrl: String,
        val workDir: File,
    )

    fun interface Preparer {
        fun prepare(request: Request): File?
    }

    @Volatile
    var preparer: Preparer? = null

    const val OFFICIAL_AUDIO_NOTE =
        "杜比全景声由 ExoPlayer/FFmpeg 解码，听感可能与哔哩哔哩官方不一致"
}
