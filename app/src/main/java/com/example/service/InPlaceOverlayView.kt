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
    private var bgOpacity: Float = 1.0f
    private var baseMaxFontSp: Float = 15f
    private val viewLocation = IntArray(2)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpToPx(0.75f)
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    private val tempRectF = RectF()
    private val cornerRadius = dpToPx(3.5f)
    private val innerPadding = dpToPx(3f)

    fun setPatches(newPatches: List<InPlaceTextPatch>) {
        patches = newPatches
        invalidate()
    }

    fun updateStyle(inPlaceBgOpacity: Float, fontSizeSp: Float) {
        bgOpacity = inPlaceBgOpacity.coerceIn(0.40f, 1.0f)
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

        getLocationOnScreen(viewLocation)
        val offsetX = -viewLocation[0].toFloat()
        val offsetY = -viewLocation[1].toFloat()

        val bgAlpha = (bgOpacity.coerceIn(0.40f, 1.0f) * 255f).roundToInt().coerceIn(0, 255)
        bgPaint.color = Color.argb(bgAlpha, 0, 0, 0)
        borderPaint.color = Color.argb(38, 255, 255, 255)
        textPaint.color = Color.WHITE

        for (patch in patches) {
            val rect = patch.screenRect
            if (rect.width() <= 4 || rect.height() <= 4) continue

            tempRectF.set(
                rect.left.toFloat() + offsetX,
                rect.top.toFloat() + offsetY,
                rect.right.toFloat() + offsetX,
                rect.bottom.toFloat() + offsetY
            )
            canvas.drawRoundRect(tempRectF, cornerRadius, cornerRadius, bgPaint)
            canvas.drawRoundRect(tempRectF, cornerRadius, cornerRadius, borderPaint)

            val availWidth = max(16, (rect.width() - innerPadding * 2).roundToInt())
            val availHeight = max(14, (rect.height() - innerPadding * 2).roundToInt())

            val fittedLayout = buildFittedLayout(
                text = patch.translatedText,
                availWidth = availWidth,
                availHeight = availHeight
            )

            val yOffset = tempRectF.top + innerPadding + max(0f, (availHeight - fittedLayout.height) / 2f)
            canvas.withTranslation(tempRectF.left + innerPadding, yOffset) {
                fittedLayout.draw(this)
            }
        }
    }

    private fun buildFittedLayout(
        text: String,
        availWidth: Int,
        availHeight: Int
    ): StaticLayout {
        val minSizePx = spToPx(7.5f)
        val maxSizePx = min(spToPx(baseMaxFontSp + 2f), max(minSizePx, availHeight * 0.80f))
        var currentSize = maxSizePx
        val stepPx = dpToPx(0.5f)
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
            currentSize -= stepPx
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
