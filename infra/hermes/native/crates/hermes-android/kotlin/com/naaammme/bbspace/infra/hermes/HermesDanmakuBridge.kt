package com.naaammme.bbspace.infra.hermes

import android.view.Surface

object HermesDanmakuBridge {
    init {
        System.loadLibrary("hermes_android")
    }

    external fun nativeCreate(rasterizer: HermesDrawingCacheFiller, preferVulkan: Boolean): Long
    external fun nativeDestroy(engineHandle: Long)
    external fun nativeBindSurface(engineHandle: Long, surface: Surface)
    external fun nativeUnbindSurface(engineHandle: Long)
    external fun nativeResize(engineHandle: Long, widthPx: Int, heightPx: Int)
    external fun nativePlayback(engineHandle: Long, positionMs: Long, playing: Boolean, speed: Float)
    external fun nativeReplaceWindow(
        engineHandle: Long,
        textBytes: ByteArray,
        textLengths: IntArray,
        timelines: LongArray,
        modes: IntArray,
        fontSizesPx: FloatArray,
        colors: IntArray,
        priorities: IntArray,
        preserveActive: Boolean
    ): Boolean
    external fun nativeAppendLiveBatch(
        engineHandle: Long,
        textBytes: ByteArray,
        textLengths: IntArray,
        durationsMs: LongArray,
        modes: IntArray,
        fontSizesPx: FloatArray,
        colors: IntArray
    )
    external fun nativeSeekToUs(engineHandle: Long, timestampUs: Long)
    external fun nativeUpdateSettings(
        engineHandle: Long,
        trackHeightPx: Float,
        bottomPaddingRatio: Float,
        horizontalGapPx: Float,
        maxActiveDanmaku: Int,
        preventOverlap: Boolean,
        opacity: Float,
        textScale: Float,
        strokeScale: Float,
        scrollSpeed: Float
    )
    external fun nativeSetFilters(
        engineHandle: Long,
        blockedKindBits: Int,
        mergeDuplicates: Boolean
    )
    external fun nativeClear(engineHandle: Long)
}
