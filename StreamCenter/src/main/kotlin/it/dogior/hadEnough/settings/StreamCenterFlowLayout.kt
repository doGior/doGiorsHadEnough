package it.dogior.hadEnough.settings

import android.content.Context
import android.view.View
import android.view.ViewGroup

/** Places its children in a row and continues on the next line when the space ends. */
internal class StreamCenterFlowLayout(context: Context, private val gap: Int) : ViewGroup(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec).takeIf { MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED }
            ?: Int.MAX_VALUE
        val inner = available - paddingLeft - paddingRight
        visibleChildren().forEach { child ->
            child.measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        }
        var usedWidth = 0
        val height = arrange(inner) { child, x, _ -> usedWidth = maxOf(usedWidth, x + child.measuredWidth) }
        setMeasuredDimension(
            resolveSize(usedWidth + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(height + paddingTop + paddingBottom, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        arrange(right - left - paddingLeft - paddingRight) { child, x, y ->
            child.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + child.measuredWidth, paddingTop + y + child.measuredHeight)
        }
    }

    private fun arrange(width: Int, place: (View, Int, Int) -> Unit): Int {
        var x = 0
        var y = 0
        var lineHeight = 0
        visibleChildren().forEach { child ->
            if (x > 0 && x + child.measuredWidth > width) {
                x = 0
                y += lineHeight + gap
                lineHeight = 0
            }
            place(child, x, y)
            x += child.measuredWidth + gap
            lineHeight = maxOf(lineHeight, child.measuredHeight)
        }
        return y + lineHeight
    }

    private fun visibleChildren() = (0 until childCount).map(::getChildAt).filter { it.visibility != View.GONE }
}
