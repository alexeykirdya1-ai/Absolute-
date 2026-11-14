package com.absolute.browser.view

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/**
 * A [FrameLayout] that always measures itself to the full display width.
 *
 * [androidx.drawerlayout.widget.DrawerLayout] reserves a 64dp "peek" margin for drawer views,
 * which would otherwise stop the tab switcher from covering the whole screen like mobile Chrome.
 * This container deliberately ignores that constraint for the tab drawer.
 */
class FullWidthFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val screenWidth = resources.displayMetrics.widthPixels
        val spec = MeasureSpec.makeMeasureSpec(screenWidth, MeasureSpec.EXACTLY)
        super.onMeasure(spec, heightMeasureSpec)
        setMeasuredDimension(screenWidth, measuredHeight)
    }
}
