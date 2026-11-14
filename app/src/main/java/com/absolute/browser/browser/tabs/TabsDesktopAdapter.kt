package com.absolute.browser.browser.tabs

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Color
import android.view.ViewGroup
import androidx.core.widget.TextViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.absolute.browser.R
import com.absolute.browser.controller.UIController
import com.absolute.browser.extensions.desaturate
import com.absolute.browser.extensions.inflater
import com.absolute.browser.extensions.tint
import com.absolute.browser.preference.UserPreferences
import com.absolute.browser.utils.ThemeUtils
import com.absolute.browser.utils.Utils

/**
 * The adapter for horizontal desktop style browser tabs.
 */
class TabsDesktopAdapter(
    context: Context,
    private val resources: Resources,
    private val uiController: UIController,
    private val userPreferences: UserPreferences
) : RecyclerView.Adapter<TabViewHolder>() {

    private var tabList: List<TabViewState> = emptyList()

    fun showTabs(tabs: List<TabViewState>) {
        val oldList = tabList
        tabList = tabs

        DiffUtil.calculateDiff(TabViewStateDiffCallback(oldList, tabList)).dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(viewGroup: ViewGroup, i: Int): TabViewHolder {
        val view = viewGroup.context.inflater.inflate(R.layout.tab_list_item_horizontal, viewGroup, false)
        return TabViewHolder(
            view = view,
            onTabClicked = { position -> uiController.tabClicked(position) },
            onTabClosed = { position -> uiController.tabCloseClicked(position) },
            onTabMenuClicked = { position, _ -> uiController.showCloseDialog(position) }
        )
    }

    override fun onBindViewHolder(holder: TabViewHolder, position: Int) {
        val web = tabList[position]

        holder.txtTitle?.text = web.title
        updateViewHolderAppearance(holder, web.favicon, web.isForegroundTab)
        updateViewHolderFavicon(holder, web.favicon, web.isForegroundTab)
    }

    private fun updateViewHolderFavicon(viewHolder: TabViewHolder, favicon: Bitmap?, isForeground: Boolean) {
        favicon?.let {
            if (isForeground) {
                viewHolder.favicon?.setImageBitmap(it)
            } else {
                viewHolder.favicon?.setImageBitmap(it.desaturate())
            }
        } ?: viewHolder.favicon?.setImageResource(R.drawable.ic_webpage)
    }

    private fun updateViewHolderAppearance(viewHolder: TabViewHolder, favicon: Bitmap?, isForeground: Boolean) {
        if (isForeground) {
            val foregroundDrawable = resources.getDrawable(R.drawable.desktop_tab_selected)
            foregroundDrawable.tint(ThemeUtils.getColorBackground(uiController as Context))
            if (uiController.isColorMode()) {
                foregroundDrawable.tint(uiController.getUiColor())
            }
            viewHolder.txtTitle?.let { TextViewCompat.setTextAppearance(it, R.style.boldText) }
            viewHolder.layout.background = foregroundDrawable
            uiController.changeToolbarBackground(favicon, foregroundDrawable)
        } else {
            val backgroundDrawable = resources.getDrawable(R.drawable.desktop_tab)
            backgroundDrawable.tint(Utils.mixTwoColors(ThemeUtils.getColorBackground(uiController as Context), Color.BLACK, 0.85f))
            viewHolder.txtTitle?.let { TextViewCompat.setTextAppearance(it, R.style.normalText) }
            viewHolder.layout.background = backgroundDrawable
        }
    }

    override fun getItemCount() = tabList.size

}
