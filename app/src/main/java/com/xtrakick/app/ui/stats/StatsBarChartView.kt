package com.xtrakick.app.ui.stats

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Lightweight rounded bar chart view used for both daily watch time and 24-hour activity.
 */
class StatsBarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    data class Bar(
        val label: String,
        val value: Long,
    )

    private var bars: List<Bar> = emptyList()
    private var labelStep: Int = 1

    private val density = resources.displayMetrics.density

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#53FC18")
        style = Paint.Style.FILL
    }

    private val emptyBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#24FFFFFF")
        style = Paint.Style.FILL
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#18FFFFFF")
        strokeWidth = density
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9AA6B8")
        textSize = 10f * density
        textAlign = Paint.Align.CENTER
    }

    private val barRect = RectF()

    fun setData(items: List<Bar>, labelInterval: Int = 1) {
        bars = items
        labelStep = labelInterval.coerceAtLeast(1)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val count = bars.size
        if (count == 0) return

        val padLeft = paddingLeft.toFloat()
        val padRight = paddingRight.toFloat()
        val padTop = paddingTop.toFloat() + 6f * density
        val labelSpace = 18f * density
        val padBottom = paddingBottom.toFloat() + labelSpace

        val chartWidth = (width - padLeft - padRight).coerceAtLeast(1f)
        val chartHeight = (height - padTop - padBottom).coerceAtLeast(1f)
        val baselineY = padTop + chartHeight

        // Subtle horizontal guide lines
        canvas.drawLine(padLeft, padTop, padLeft + chartWidth, padTop, gridPaint)
        canvas.drawLine(padLeft, padTop + chartHeight * 0.5f, padLeft + chartWidth, padTop + chartHeight * 0.5f, gridPaint)
        canvas.drawLine(padLeft, baselineY, padLeft + chartWidth, baselineY, gridPaint)

        val maxVal = bars.maxOfOrNull { it.value }?.coerceAtLeast(1L) ?: 1L
        val slotWidth = chartWidth / count
        val gap = (slotWidth * 0.28f).coerceIn(2f * density, 8f * density)
        val barWidth = (slotWidth - gap).coerceAtLeast(2f * density)
        val cornerRadius = (barWidth * 0.45f).coerceAtMost(5f * density)
        val minNonZeroHeight = 4f * density
        val emptyHeight = 2f * density

        val labelY = baselineY + 13f * density

        for (i in 0 until count) {
            val item = bars[i]
            val centerX = padLeft + slotWidth * i + slotWidth * 0.5f
            val left = centerX - barWidth * 0.5f
            val right = centerX + barWidth * 0.5f

            if (item.value > 0L) {
                val ratio = (item.value.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                val h = (chartHeight * ratio).coerceAtLeast(minNonZeroHeight)
                barRect.set(left, baselineY - h, right, baselineY)
                canvas.drawRoundRect(barRect, cornerRadius, cornerRadius, barPaint)
            } else {
                barRect.set(left, baselineY - emptyHeight, right, baselineY)
                canvas.drawRoundRect(barRect, cornerRadius, cornerRadius, emptyBarPaint)
            }

            if (i % labelStep == 0 || i == count - 1) {
                if (item.label.isNotEmpty()) {
                    canvas.drawText(item.label, centerX, labelY, labelPaint)
                }
            }
        }
    }
}
