package com.example.rotationtracker

import android.content.Context
import android.util.AttributeSet
import androidx.core.widget.NestedScrollView
import kotlin.math.min

/**
 * Grows with its content up to `maxHeight`, then scrolls. Being a NestedScrollView, it
 * hands the rest of a swipe to the page once it reaches its own top or bottom.
 */
class MaxHeightScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : NestedScrollView(context, attrs, defStyleAttr) {

    private val maxHeight: Int

    init {
        val a = context.obtainStyledAttributes(attrs, R.styleable.MaxHeightScrollView)
        maxHeight = a.getDimensionPixelSize(R.styleable.MaxHeightScrollView_maxHeight, 0)
        a.recycle()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (maxHeight <= 0) return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        // Inside the page's scroll (and the history list) the offer is "any height": cap it.
        val limit = if (mode == MeasureSpec.UNSPECIFIED) maxHeight else min(MeasureSpec.getSize(heightMeasureSpec), maxHeight)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
    }
}
