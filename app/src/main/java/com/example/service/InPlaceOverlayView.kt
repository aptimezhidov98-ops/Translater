package com.example.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import androidx.core.graphics.withTranslation
import com.example.model.InPlaceTextPatch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class InPlaceOverlayView(context: Context) : View(context) {

    private var patches: List<InPlaceTextPatch> = emptyList()
    private var hudOpacity: Float = 0.94f
    private var baseMaxFontSp: Float = 15f

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpToPx(1f)
        color = Color.argb(95, 56, 189, 248)
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    private val tempRectF = RectF()
    private val cornerRadius = dpToPx(6f)
    private val innerPadding = dpToPx(4f)

    fun setPatches(newPatches: List<InPlaceTextPatch>) {
        patches = newPatches
        invalidate()
    }

    fun updateStyle(opacity: Float, fontSizeSp: Float) {
        hudOpacity = opacity.coerceIn(0.65f, 1.0f)
        baseMaxFontSp = fontSizeSp
        invalidate()
    }

    fun clearPatches() {
        if (patches.isNotEmpty()) {
            patches = emptyList()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (patches.isEmpty()) return

        for (patch in patches) {
            val rect = patch.screenRect
            if (rect.width() <= 4 || rect.height() <= 4) continue

            // Ensure high opacity so original text behind patch is cleanly hidden
            val alpha = (max(0.84f, hudOpacity) * 255).roundToInt().coerceIn(210, 255)
            bgPaint.color = Color.argb(
                alpha,
                Color.red(patch.backgroundColor),
                Color.green(patch.backgroundColor),
                Color.blue(patch.backgroundColor)
            )

            tempRectF.set(
                rect.left.toFloat(),
                rect.top.toFloat(),
                rect.right.toFloat(),
                rect.bottom.toFloat()
            )
            canvas.drawRoundRect(tempRectF, cornerRadius, cornerRadius, bgPaint)
            canvas.drawRoundRect(tempRectF, cornerRadius, cornerRadius, borderPaint)

            val availWidth = max(16, (rect.width() - innerPadding * 2).roundToInt())
            val availHeight = max(14, (rect.height() - innerPadding * 2).roundToInt())

            textPaint.color = patch.textColor
            val fittedLayout = buildFittedLayout(
                text = patch.translatedText,
                availWidth = availWidth,
                availHeight = availHeight
            )

            val yOffset = rect.top + innerPadding + max(0f, (availHeight - fittedLayout.height) / 2f)
            canvas.withTranslation(rect.left + innerPadding, yOffset) {
                fittedLayout.draw(this)
            }
        }
    }

    private fun buildFittedLayout(
        text: String,
        availWidth: Int,
        availHeight: Int
    ): StaticLayout {
        val minSizePx = spToPx(8.5f)
        val maxSizePx = min(spToPx(baseMaxFontSp + 2f), max(minSizePx, availHeight * 0.78f))
        var currentSize = maxSizePx
        val alignment = if (text.length < 28 && !text.contains('\n')) {
            Layout.Alignment.ALIGN_CENTER
        } else {
            Layout.Alignment.ALIGN_NORMAL
        }

        while (currentSize > minSizePx) {
            textPaint.textSize = currentSize
            val layout = StaticLayout.Builder
                .obtain(text, 0, text.length, textPaint, availWidth)
                .setAlignment(alignment)
                .setLineSpacing(0f, 1.02f)
                .setIncludePad(false)
                .build()
            if (layout.height <= availHeight) {
                return layout
            }
            currentSize -= dpToPx(1f)
        }

        textPaint.textSize = minSizePx
        return StaticLayout.Builder
            .obtain(text, 0, text.length, textPaint, availWidth)
            .setAlignment(alignment)
            .setLineSpacing(0f, 1.0f)
            .setIncludePad(false)
            .build()
    }

    private fun dpToPx(dp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics)

    private fun spToPx(sp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
}
