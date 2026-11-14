package com.absolute.browser.browser.tabs

import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.absolute.browser.R

/**
 * The [RecyclerView.ViewHolder] for both grid cards and compact list rows of the tab switcher.
 */
class TabViewHolder(
    view: View,
    private val onTabClicked: (Int) -> Unit,
    private val onTabClosed: (Int) -> Unit,
    private val onTabMenuClicked: (Int, View) -> Unit
) : RecyclerView.ViewHolder(view) {

    val txtTitle: TextView? = view.findViewById(R.id.textTab)
    val favicon: ImageView? = view.findViewById(R.id.faviconTab)
    val exitButton: View? = view.findViewById(R.id.deleteAction)
    val menuButton: View? = view.findViewById(R.id.tab_card_menu)
    val layout: View = view.findViewById(R.id.tab_item_background)
    val cardHeader: View? = view.findViewById(R.id.tab_card_header)
    val faviconButton: View? = view.findViewById(R.id.favicon_button)
    val thumbnail: ImageView? = view.findViewById(R.id.thumbnailTab)
    val placeholderTab: View? = view.findViewById(R.id.placeholderTab)
    val placeholderIcon: ImageView? = view.findViewById(R.id.placeholderIcon)
    val placeholderUrl: TextView? = view.findViewById(R.id.placeholderUrl)

    init {
        exitButton?.setOnClickListener {
            val position = bindingAdapterPosition
            if (position != RecyclerView.NO_POSITION) onTabClosed(position)
        }
        layout.setOnClickListener {
            val position = bindingAdapterPosition
            if (position != RecyclerView.NO_POSITION) onTabClicked(position)
        }
        menuButton?.setOnClickListener {
            val position = bindingAdapterPosition
            if (position != RecyclerView.NO_POSITION) onTabMenuClicked(position, menuButton)
        }
    }
}

/**
 * The [RecyclerView.ViewHolder] for the group card in the switcher. The card shows the group
 * avatar and title in the header and a small preview grid of the member tabs below.
 */
class TabGroupViewHolder(
    view: View,
    private val onGroupClicked: (Int) -> Unit,
    private val onGroupMenuClicked: (Int, View) -> Unit,
    private val onGroupClosed: (Int) -> Unit
) : RecyclerView.ViewHolder(view) {

    val layout: View = view.findViewById(R.id.tab_group_background)
    val header: View? = view.findViewById(R.id.tab_group_header)
    val icon: ImageView? = view.findViewById(R.id.tab_group_icon)
    val title: TextView? = view.findViewById(R.id.tab_group_title)
    val menu: View? = view.findViewById(R.id.tab_group_menu)
    val close: View? = view.findViewById(R.id.tab_group_close)
    val previews: LinearLayout? = view.findViewById(R.id.tab_group_previews)

    init {
        layout.setOnClickListener {
            val position = bindingAdapterPosition
            if (position != RecyclerView.NO_POSITION) onGroupClicked(position)
        }
        menu?.setOnClickListener {
            val position = bindingAdapterPosition
            if (position != RecyclerView.NO_POSITION) onGroupMenuClicked(position, menu)
        }
        close?.setOnClickListener {
            val position = bindingAdapterPosition
            if (position != RecyclerView.NO_POSITION) onGroupClosed(position)
        }
    }
}
