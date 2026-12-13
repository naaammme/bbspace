package com.naaammme.bbspace.infra.player.danmaku

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.text.TextPaint
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.naaammme.bbspace.core.model.DanmakuConfig
import com.naaammme.bbspace.core.model.DanmakuWindow
import com.naaammme.bbspace.core.model.LiveRoomMessage
import com.naaammme.bbspace.infra.hermes.HermesDanmakuBridge
import com.naaammme.bbspace.infra.hermes.HermesTextRasterizer
import java.io.ByteArrayOutputStream
import kotlin.math.ceil

internal class HermesSurfaceView(context: Context) :
    SurfaceView(context), SurfaceHolder.Callback {

    private var engine = 0L
    private var lastWidth = 0
    private var lastHeight = 0
    private var config: DanmakuConfig? = null
    private var window: DanmakuWindow? = null
    private val density = resources.displayMetrics.density
    private val textPaint = TextPaint()

    init {
        setZOrderMediaOverlay(true)
        setWillNotDraw(true)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        holder.setFormat(PixelFormat.TRANSPARENT)
        holder.addCallback(this)
    }

    fun start() {
        engine = HermesDanmakuBridge.nativeCreate(HermesTextRasterizer(), 1f, 1f)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            holder.surface.setFrameRate(60f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
        }
        HermesDanmakuBridge.nativeBindSurface(engine, holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        if (width == lastWidth && height == lastHeight) return
        lastWidth = width
        lastHeight = height
        HermesDanmakuBridge.nativeResize(engine, width, height)
        updateSettings(height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        lastWidth = 0
        lastHeight = 0
        HermesDanmakuBridge.nativeUnbindSurface(engine)
    }

    fun release() {
        lastWidth = 0
        lastHeight = 0
        holder.removeCallback(this)
        // nativeDestroy 会停止渲染线程并在退出前同步解绑 Surface，无需提前再阻塞一次 unbind。
        HermesDanmakuBridge.nativeDestroy(engine)
        engine = 0L
    }

    fun syncPlayback(positionMs: Long, playing: Boolean, speed: Float) {
        HermesDanmakuBridge.nativePlayback(engine, positionMs, playing, speed)
    }

    fun seekTo(positionMs: Long) {
        HermesDanmakuBridge.nativeSeekToUs(engine, positionMs.coerceAtLeast(0L) * 1_000L)
    }

    fun replaceWindow(next: DanmakuWindow?, preserveActive: Boolean = false) {
        if (window == next) return
        if (next == null) {
            if (!preserveActive) clear()
            return
        }
        val count = next.items.size
        val batch = DanmakuBatch(count)
        val timelines = LongArray(count * 2)
        val priorities = IntArray(count)
        next.items.forEachIndexed { index, item ->
            batch.write(index, item.content, item.mode, item.fontSize, item.color)
            timelines[index * 2] = item.progressMs.toLong()
            timelines[index * 2 + 1] = durationMs(item.mode)
            priorities[index] = if (item.pool == 0) 0 else 1
        }
        if (HermesDanmakuBridge.nativeReplaceWindow(
                engine,
                batch.text.toByteArray(),
                batch.textLengths,
                timelines,
                batch.modes,
                batch.sizes,
                batch.colors,
                priorities,
                preserveActive
            )
        ) {
            window = next
        }
    }

    fun appendLive(items: List<LiveRoomMessage>) {
        val count = items.size
        if (count == 0) return
        val batch = DanmakuBatch(count)
        val durations = LongArray(count)
        items.forEachIndexed { index, item ->
            batch.write(index, item.content, item.mode, item.fontSize, item.color)
            durations[index] = durationMs(item.mode)
        }
        if (batch.text.size() == 0) return
        HermesDanmakuBridge.nativeAppendLiveBatch(
            engine,
            batch.text.toByteArray(),
            batch.textLengths,
            durations,
            batch.modes,
            batch.sizes,
            batch.colors
        )
    }

    private inner class DanmakuBatch(count: Int) {
        val text = ByteArrayOutputStream(count * 24)
        val textLengths = IntArray(count)
        val modes = IntArray(count)
        val sizes = FloatArray(count)
        val colors = IntArray(count)

        fun write(index: Int, content: String, mode: Int, fontSize: Int, color: Int) {
            val trimmed = content.trim()
            if (trimmed.isNotEmpty()) {
                val utf8 = trimmed.toByteArray(Charsets.UTF_8)
                text.write(utf8)
                textLengths[index] = utf8.size
            }
            modes[index] = mode
            sizes[index] = fontSizePx(fontSize)
            colors[index] = color
        }
    }

    fun clear() {
        window = null
        HermesDanmakuBridge.nativeClear(engine)
    }

    fun applyConfig(next: DanmakuConfig) {
        if (config == next) return
        config = next
        if (lastHeight > 0) updateSettings(lastHeight)
        val blockedKinds = (if (next.showScrollRl) 0 else 1) or
            (if (next.showTop) 0 else 4) or (if (next.showBottom) 0 else 8)
        HermesDanmakuBridge.nativeSetFilters(engine, blockedKinds, emptyArray(), false, next.mergeDuplicates)
    }

    private fun updateSettings(height: Int) {
        val current = config ?: return
        if (height <= 0) return
        val baseFontSizePx = fontSizePx(25)
        textPaint.textSize = baseFontSizePx * current.textScale
        val metrics = textPaint.fontMetrics
        val extraStrokePx = if (current.strokeScale > 1f) {
            val baseStrokePx = (baseFontSizePx * 0.032f).coerceIn(1f, 2.5f)
            ceil((current.strokeScale - 1f) * baseStrokePx * current.textScale)
        } else {
            0f
        }
        val (maxActive, preventOverlap) = when (current.densityLevel) {
            0 -> 20 to true
            2 -> 200 to false
            else -> 120 to true
        }
        HermesDanmakuBridge.nativeUpdateSettings(
            engine,
            ceil(metrics.descent - metrics.ascent) + 7f + extraStrokePx,
            0f,
            height * (1f - current.areaPercent / 100f),
            4f * density,
            maxActive,
            preventOverlap,
            current.opacity,
            current.textScale,
            current.strokeScale,
            current.speed
        )
    }

    private fun fontSizePx(size: Int) =
        size.coerceIn(18, 36) * (density - 0.6f).coerceAtLeast(1f) * 0.6f

    private fun durationMs(mode: Int) = if (mode == 4 || mode == 5) 4_000L else 8_000L
}
