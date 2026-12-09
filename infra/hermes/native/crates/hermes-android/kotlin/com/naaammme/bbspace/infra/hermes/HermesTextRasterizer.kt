package com.naaammme.bbspace.infra.hermes

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import kotlin.math.ceil

fun interface HermesDrawingCacheFiller {
    // Calls can arrive on multiple threads. Return an ARGB_8888 Bitmap sized to the
    // rasterized bounds and keep its contents valid through the JNI callback.
    // When bit 24 (0x01000000) of colorRgb is clear and stroke is absent or opaque black,
    // draw white fill so native can compact grayscale bitmaps into MaskStrokeRg8.
    fun rasterize(
        text: String,
        fontSizePx: Float,
        colorRgb: Int,
        strokeWidthPx: Float,
        strokeColorArgb: Int
    ): Bitmap?
}

class HermesTextRasterizer : HermesDrawingCacheFiller {
    private val scratch = object : ThreadLocal<RasterizerScratch>() {
        override fun initialValue(): RasterizerScratch = RasterizerScratch()
    }

    override fun rasterize(
        text: String,
        fontSizePx: Float,
        colorRgb: Int,
        strokeWidthPx: Float,
        strokeColorArgb: Int
    ): Bitmap? {
        if (text.isBlank() || !fontSizePx.isFinite() || fontSizePx <= 0f) return null
        val state = scratch.get() ?: return null
        return state.rasterize(text, fontSizePx, colorRgb, strokeWidthPx, strokeColorArgb)
    }

    private class RasterizerScratch {
        private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        private val canvas = Canvas()
        private var bitmap: Bitmap? = null

        fun rasterize(
            text: String,
            fontSizePx: Float,
            colorRgb: Int,
            strokeWidthPx: Float,
            strokeColorArgb: Int
        ): Bitmap? {
            if (!strokeWidthPx.isFinite() || strokeWidthPx < 0f) return null
            val strokeWidth = if (Color.alpha(strokeColorArgb) == 0) 0f else strokeWidthPx
            paint.textSize = fontSizePx
            val fm = paint.fontMetrics
            val strokePad = ceil(strokeWidth * 0.5f)
            val padding = 2f * strokePad + 2f
            val widthPx = (ceil(paint.measureText(text)) + padding).toInt().coerceIn(1, MAX_BITMAP_WIDTH)
            val heightPx = (ceil(fm.descent - fm.ascent) + padding).toInt().coerceIn(1, MAX_BITMAP_HEIGHT)

            val targetBitmap = ensureBitmap(widthPx, heightPx)
            val drawX = strokePad + 1f
            val baselineY = drawX - fm.ascent
            val forceRgba = (colorRgb and FORCE_RGBA_FLAG) != 0
            val canUseMask = !forceRgba && (strokeWidth == 0f || strokeColorArgb == Color.BLACK)
            val fill = (colorRgb and RGB_MASK) or OPAQUE_ALPHA_MASK
            drawTextOnBitmap(targetBitmap, text, drawX, baselineY,
                if (canUseMask) Color.WHITE else fill, strokeWidth, strokeColorArgb)

            return targetBitmap
        }

        private fun drawTextOnBitmap(
            targetBitmap: Bitmap,
            text: String,
            drawX: Float,
            baselineY: Float,
            fillColor: Int,
            strokeWidth: Float,
            strokeColor: Int
        ) {
            targetBitmap.eraseColor(Color.TRANSPARENT)
            canvas.setBitmap(targetBitmap)

            if (strokeWidth > 0f) {
                paint.style = Paint.Style.FILL_AND_STROKE
                paint.strokeWidth = strokeWidth
                paint.color = strokeColor
                canvas.drawText(text, drawX, baselineY, paint)
            }

            paint.style = Paint.Style.FILL
            paint.color = fillColor
            canvas.drawText(text, drawX, baselineY, paint)

            canvas.setBitmap(null)
        }

        private fun ensureBitmap(widthPx: Int, heightPx: Int): Bitmap {
            val requiredBytes = widthPx * heightPx * 4
            val current = bitmap
            if (current != null && !current.isRecycled && current.allocationByteCount >= requiredBytes) {
                current.reconfigure(widthPx, heightPx, Bitmap.Config.ARGB_8888)
                return current
            }
            val allocW = maxOf(widthPx, DEFAULT_BITMAP_WIDTH)
            val allocH = maxOf(heightPx, DEFAULT_BITMAP_HEIGHT)
            // 超大尺寸走临时 Bitmap，避免偶发长/大弹幕把线程常驻缓存永久撑大到数 MB。
            if (allocW * allocH * 4 > MAX_RETAINED_BITMAP_BYTES) {
                return Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
            }
            if (current != null && !current.isRecycled) {
                current.recycle()
            }
            val created = Bitmap.createBitmap(allocW, allocH, Bitmap.Config.ARGB_8888)
            created.reconfigure(widthPx, heightPx, Bitmap.Config.ARGB_8888)
            bitmap = created
            return created
        }
    }

    private companion object {
        const val OPAQUE_ALPHA_MASK = -0x1000000
        const val RGB_MASK = 0x00FFFFFF
        const val FORCE_RGBA_FLAG = 0x01000000
        const val MAX_BITMAP_WIDTH = 2044
        const val MAX_BITMAP_HEIGHT = 510
        const val DEFAULT_BITMAP_WIDTH = 1024
        const val DEFAULT_BITMAP_HEIGHT = 96
        const val MAX_RETAINED_BITMAP_BYTES = DEFAULT_BITMAP_WIDTH * DEFAULT_BITMAP_HEIGHT * 4 * 2
    }
}
