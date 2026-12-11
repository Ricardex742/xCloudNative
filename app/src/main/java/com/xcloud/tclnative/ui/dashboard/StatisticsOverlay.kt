package com.xcloud.tclnative.ui.dashboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.xcloud.tclnative.settings.StatisticsPosition
import com.xcloud.tclnative.settings.StatisticsSettings
import com.xcloud.tclnative.webrtc.CustomStatistics
import kotlin.math.roundToInt

internal class StatisticsOverlay(context: Context) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (density * value).roundToInt()
    private val readouts = ReadoutRows(context, dp(6))
    private val status = textView(0xffdce9e7.toInt())
    private val details = textView(0xffdce9e7.toInt()).apply { typeface = Typeface.MONOSPACE }
    private val cells = mutableListOf<MetricCell>()
    private var textSizeSp = 0
    private var panelOpacity = -1

    init {
        orientation = VERTICAL
        visibility = GONE
        setPadding(dp(7), dp(7), dp(7), dp(7))
        addView(readouts, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        for (line in listOf(status, details)) {
            line.setPadding(dp(5), dp(3), dp(5), dp(3))
            addView(line, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
    }

    // The position preferences refer to physical screen corners in every layout direction.
    @SuppressLint("RtlHardcoded")
    fun place(settings: StatisticsSettings, cutout: Rect, leftControl: Int = 0, rightControl: Int = 0) {
        val top = settings.position == StatisticsPosition.TOP_LEFT || settings.position == StatisticsPosition.TOP_RIGHT
        val left = settings.position == StatisticsPosition.TOP_LEFT || settings.position == StatisticsPosition.BOTTOM_LEFT
        val gravity = (if (top) Gravity.TOP else Gravity.BOTTOM) or (if (left) Gravity.LEFT else Gravity.RIGHT)
        val gap = dp(8)
        val leftMargin = gap + cutout.left + if (top) leftControl else 0
        val rightMargin = gap + cutout.right + if (top) rightControl else 0
        val topMargin = gap + cutout.top
        val bottomMargin = gap + cutout.bottom
        val previous = layoutParams as? FrameLayout.LayoutParams
        if (previous?.gravity != gravity || previous.leftMargin != leftMargin || previous.rightMargin != rightMargin ||
            previous.topMargin != topMargin || previous.bottomMargin != bottomMargin) {
            layoutParams = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, gravity).apply {
                setMargins(leftMargin, topMargin, rightMargin, bottomMargin)
            }
        }
        if (panelOpacity != settings.background) {
            panelOpacity = settings.background
            background = card(0x0c1818, panelOpacity * 255 / 100, 12).apply {
                setStroke(dp(1), argb(0xb2ffdf, panelOpacity * 40 / 100))
            }
            cells.forEach { it.applyAppearance() }
        }
        if (textSizeSp != settings.textSize) {
            textSizeSp = settings.textSize
            status.textSize = textSizeSp.toFloat()
            details.textSize = textSizeSp.toFloat()
            cells.forEach { it.applyAppearance() }
        }
    }

    fun show(metrics: List<CustomStatistics.Readout>, statusText: String, detailText: String) {
        while (cells.size < metrics.size) {
            val cell = MetricCell()
            cells += cell
            readouts.addView(cell, ViewGroup.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        cells.forEachIndexed { index, cell ->
            val metric = metrics.getOrNull(index)
            cell.visibility = if (metric == null) GONE else VISIBLE
            if (metric != null) cell.bind(metric)
        }
        readouts.visibility = if (metrics.isEmpty()) GONE else VISIBLE
        status.update(statusText)
        details.update(detailText)
        visibility = if (metrics.isEmpty() && statusText.isEmpty() && detailText.isEmpty()) GONE else VISIBLE
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthLimit = dp(if (details.visibility == VISIBLE) 680 else 510)
        val availableWidth = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) widthLimit
            else minOf(widthLimit, MeasureSpec.getSize(widthMeasureSpec))
        super.onMeasure(MeasureSpec.makeMeasureSpec(availableWidth, MeasureSpec.AT_MOST), heightMeasureSpec)
    }

    private inner class MetricCell : LinearLayout(context) {
        private val label = textView(0xffb8d5cf.toInt()).apply { maxLines = 1 }
        private val value = textView(0xffeffff8.toInt()).apply {
            maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fontFeatureSettings = "tnum"
        }

        init {
            orientation = VERTICAL
            addView(label, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(value, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(2) })
            applyAppearance()
        }

        fun applyAppearance() {
            label.textSize = (if (textSizeSp <= 10) textSizeSp else textSizeSp - 1).toFloat()
            value.textSize = textSizeSp + 3f
            val scale = textSizeSp.coerceIn(5, 10) / 10f
            minimumWidth = dp((64 * scale).roundToInt())
            val horizontal = dp((9 * scale).roundToInt())
            val vertical = dp((5 * scale).roundToInt())
            setPadding(horizontal, vertical, horizontal, vertical)
            background = card(0xc4ffec, panelOpacity * 26 / 100, 7)
        }

        fun bind(metric: CustomStatistics.Readout) {
            label.update(metric.field.label)
            value.update(metric.value)
        }
    }

    private fun textView(color: Int) = TextView(context).apply {
        includeFontPadding = false
        ellipsize = TextUtils.TruncateAt.END
        setTextColor(color)
    }

    private fun TextView.update(value: String) {
        if (!value.contentEquals(text)) text = value
        val next = if (value.isEmpty()) GONE else VISIBLE
        if (visibility != next) visibility = next
    }

    private fun card(color: Int, alpha: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(argb(color, alpha))
    }

    private fun argb(rgb: Int, alpha: Int) = (alpha shl 24) or rgb

    /** Wrap whole readouts together when the preferred corner has less horizontal space. */
    private class ReadoutRows(context: Context, private val gap: Int) : ViewGroup(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val maxWidth = MeasureSpec.getSize(widthMeasureSpec)
            var rowWidth = 0
            var rowHeight = 0
            var width = 0
            var height = 0
            for (index in 0 until childCount) {
                val child = getChildAt(index)
                if (child.visibility == GONE) continue
                measureChild(child, widthMeasureSpec, heightMeasureSpec)
                if (rowWidth != 0 && rowWidth + gap + child.measuredWidth > maxWidth) {
                    width = maxOf(width, rowWidth)
                    height += rowHeight + gap
                    rowWidth = 0
                    rowHeight = 0
                }
                rowWidth += child.measuredWidth + if (rowWidth == 0) 0 else gap
                rowHeight = maxOf(rowHeight, child.measuredHeight)
            }
            setMeasuredDimension(resolveSize(maxOf(width, rowWidth), widthMeasureSpec),
                resolveSize(height + rowHeight, heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            var x = 0
            var y = 0
            var rowHeight = 0
            for (index in 0 until childCount) {
                val child = getChildAt(index)
                if (child.visibility == GONE) continue
                val next = if (x == 0) 0 else x + gap
                if (next + child.measuredWidth > width && x > 0) {
                    x = 0
                    y += rowHeight + gap
                    rowHeight = 0
                } else x = next
                val start = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - x - child.measuredWidth else x
                child.layout(start, y, start + child.measuredWidth, y + child.measuredHeight)
                x += child.measuredWidth
                rowHeight = maxOf(rowHeight, child.measuredHeight)
            }
        }
    }
}
