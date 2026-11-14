package com.absolute.browser.browser.tabs

import android.app.Application
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.absolute.browser.R
import com.absolute.browser.browser.TabsManager
import com.absolute.browser.controller.UIController
import com.absolute.browser.utils.DrawableUtils
import com.absolute.browser.utils.isStartPageUrl
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * The modal panel shown when a tab group card is opened. It mirrors the Chrome group view: a
 * header with a close cross, group avatar and title, an add button and the group actions menu,
 * followed by a two-column grid of the ordinary tab cards.
 */
class TabGroupDialog(
    private val context: Context,
    private val uiController: UIController,
    private val groupId: String,
    private val onChanged: () -> Unit
) {

    private val dialog = Dialog(context)
    private val manager: TabsManager get() = uiController.getTabModel()

    private val titleView: TextView
    private val avatarIcon: ImageView
    private val avatarContainer: View
    private val tabsList: RecyclerView
    private val listAdapter = GroupTabsAdapter()
    private val letterIcons = object : android.util.LruCache<String, Bitmap>(32) {}
    private var dragCenterX = 0f
    private var dragCenterY = 0f
    private var draggedItemView: View? = null

    /**
     * Lets the user reorder the group tabs. Dropping a card outside the list detaches that tab
     * from the group so it returns to the ordinary switcher.
     */
    private val dragHelper by lazy {
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or
                ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT,
            0
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from != RecyclerView.NO_POSITION && to != RecyclerView.NO_POSITION) {
                    listAdapter.moveItem(from, to)
                }
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun onChildDraw(
                canvas: android.graphics.Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                super.onChildDraw(
                    canvas, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive
                )
                if (isCurrentlyActive) {
                    val item = viewHolder.itemView
                    draggedItemView = item
                    dragCenterX = item.x + item.width / 2f
                    dragCenterY = item.y + item.height / 2f
                }
            }

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder
            ) {
                super.clearView(recyclerView, viewHolder)
                val position = viewHolder.bindingAdapterPosition
                val tab = listAdapter.tabAt(position) ?: run {
                    refresh()
                    return
                }
                val member = manager.allTabs.firstOrNull { it.id == tab.id }
                if (member == null) {
                    refresh()
                    return
                }
                if (isOutsideList()) {
                    manager.removeFromGroup(member)
                    refresh()
                } else {
                    manager.reorderGroupTabs(groupId, listAdapter.orderedIds())
                }
            }
        })
    }

    private fun isOutsideList(): Boolean {
        if (dragCenterX < 0f || dragCenterX > tabsList.width) {
            return true
        }
        if (dragCenterY < 0f) {
            return true
        }
        // While there are rows below the visible ones, dropping near the bottom only reorders.
        val lastPosition = listAdapter.itemCount - 1
        val lastVisible = (tabsList.layoutManager as? GridLayoutManager)
            ?.findLastVisibleItemPosition() ?: lastPosition
        if (lastVisible < lastPosition) {
            return false
        }
        // Dropping the card in the empty area below the last row also releases it from the group.
        var contentBottom = 0f
        for (index in 0 until tabsList.childCount) {
            val child = tabsList.getChildAt(index)
            if (child === draggedItemView) continue
            contentBottom = maxOf(contentBottom, child.y + child.height)
        }
        return dragCenterY > contentBottom + dp(24)
    }

    private val group: TabsManager.TabGroup?
        get() = manager.tabGroups().firstOrNull { it.id == groupId }

    init {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val content = LayoutInflater.from(context)
            .inflate(R.layout.dialog_tab_group_detail, null, false)
        dialog.setContentView(content)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        titleView = content.findViewById(R.id.group_detail_title)
        avatarIcon = content.findViewById(R.id.group_detail_avatar_icon)
        avatarContainer = content.findViewById(R.id.group_detail_avatar)
        tabsList = content.findViewById(R.id.group_tabs_list)

        tabsList.layoutManager = GridLayoutManager(context, 2)
        tabsList.adapter = listAdapter
        dragHelper.attachToRecyclerView(tabsList)

        content.findViewById<View>(R.id.group_close).setOnClickListener {
            dialog.dismiss()
        }
        content.findViewById<View>(R.id.group_detail_add).setOnClickListener {
            showAddTabsDialog()
        }
        content.findViewById<View>(R.id.group_detail_menu).setOnClickListener { anchor ->
            showGroupActions(anchor)
        }

        dialog.setOnDismissListener {
            onChanged()
        }
    }

    fun show() {
        refresh()
        dialog.show()
        val width = context.resources.displayMetrics.widthPixels -
            2 * dp(16)
        val height = (context.resources.displayMetrics.heightPixels * 0.86f).toInt()
        dialog.window?.apply {
            setLayout(width, height)
            setGravity(Gravity.CENTER)
        }
    }

    private fun refresh() {
        val current = group
        if (current == null || current.tabs.isEmpty()) {
            dialog.dismiss()
            return
        }
        val count = current.tabs.size
        titleView.text = if (current.title.isNotBlank()) {
            current.title
        } else {
            context.resources.getQuantityString(R.plurals.tab_group_tabs, count, count)
        }

        val accentIndex = current.colorIndex
        val accent = groupColor(accentIndex)
        val avatarBackground = if (accentIndex <= 0) 0xFF5F6368.toInt() else 0xFFF1F3F4.toInt()
        avatarContainer.backgroundTintList = ColorStateList.valueOf(avatarBackground)
        val first = current.tabs.first()
        val firstStartPage = first.url.isStartPageUrl()
        val firstFavicon = first.favicon
        val avatarTint = if (accentIndex <= 0) Color.WHITE else accent
        when {
            firstStartPage -> {
                avatarIcon.imageTintList = ColorStateList.valueOf(avatarTint)
                avatarIcon.setImageResource(R.drawable.ic_home_minimal)
            }
            firstFavicon != null -> {
                avatarIcon.imageTintList = null
                avatarIcon.setImageBitmap(firstFavicon)
            }
            else -> {
                avatarIcon.imageTintList = ColorStateList.valueOf(avatarTint)
                avatarIcon.setImageResource(R.drawable.ic_tab_stack)
            }
        }

        listAdapter.submit(current.tabs.map { it.asTabViewState() })
    }

    private fun showAddTabsDialog() {
        val current = group ?: return
        val members = current.tabs.map { it.id }.toSet()
        val candidates = manager.allTabs.filter { it.id !in members }
        if (candidates.isEmpty()) {
            Toast.makeText(context, R.string.tab_group_no_tabs_to_add, Toast.LENGTH_SHORT).show()
            return
        }
        val labels = candidates.map { it.title.ifBlank { it.url } }.toTypedArray()
        val checked = BooleanArray(candidates.size)
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.tab_group_add_tabs)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_ok) { _, _ ->
                val selected = candidates.filterIndexed { index, _ -> checked[index] }
                if (selected.isNotEmpty()) {
                    manager.addToGroup(groupId, selected)
                    refresh()
                }
            }
            .show()
    }

    private fun showGroupActions(anchor: View) {
        val current = group ?: return
        val menu = LayoutInflater.from(context)
            .inflate(R.layout.menu_group_actions, null, false)
        val popupWidth = context.resources.getDimensionPixelSize(R.dimen.tabs_overflow_width)
        val popup = PopupWindow(
            menu,
            popupWidth,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            true
        )
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.elevation = context.resources.displayMetrics.density * 10f
        popup.isOutsideTouchable = true
        popup.isFocusable = true

        menu.findViewById<View>(R.id.group_menu_close).setOnClickListener {
            popup.dismiss()
            closeGroup(current)
        }
        menu.findViewById<View>(R.id.group_menu_rename).setOnClickListener {
            popup.dismiss()
            showRenameDialog(current)
        }
        menu.findViewById<View>(R.id.group_menu_color).setOnClickListener {
            popup.dismiss()
            GroupEditDialog.show(
                context,
                context.getString(R.string.group_edit_title_edit),
                current.title,
                current.colorIndex
            ) { name, colorIndex ->
                manager.renameGroup(current.id, name)
                manager.setGroupColor(current.id, colorIndex)
                refresh()
            }
        }
        menu.findViewById<View>(R.id.group_menu_ungroup).setOnClickListener {
            popup.dismiss()
            manager.ungroup(current.id)
            dialog.dismiss()
        }
        menu.findViewById<View>(R.id.group_menu_delete).setOnClickListener {
            popup.dismiss()
            manager.ungroup(current.id)
            closeGroup(current, dismissFirst = true)
        }

        popup.showAsDropDown(anchor, anchor.width - popupWidth, dp(2))
    }

    private fun showRenameDialog(current: TabsManager.TabGroup) {
        val input = EditText(context).apply {
            setText(current.title)
            setSelection(current.title.length)
            setHint(R.string.tab_group_default_title)
            setPadding(dp(24), dp(12), dp(24), dp(4))
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.tab_group_rename)
            .setView(input)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_ok) { _, _ ->
                manager.renameGroup(current.id, input.text.toString())
                refresh()
            }
            .show()
    }

    private fun closeGroup(current: TabsManager.TabGroup, dismissFirst: Boolean = false) {
        if (dismissFirst) {
            dialog.dismiss()
        }
        val positions = current.tabs
            .mapNotNull { tab -> manager.allTabs.indexOfFirst { it.id == tab.id }.takeIf { it >= 0 } }
            .sortedDescending()
        positions.forEach { uiController.tabCloseClicked(it) }
        if (!dismissFirst) {
            dialog.dismiss()
        }
    }

    private fun groupColor(colorIndex: Int): Int {
        val colors = TabsDrawerAdapter.GROUP_COLORS
        return colors[((colorIndex % colors.size) + colors.size) % colors.size]
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun themeColor(attr: Int): Int {
        val value = android.util.TypedValue()
        context.theme.resolveAttribute(attr, value, true)
        return if (value.resourceId != 0) {
            androidx.core.content.ContextCompat.getColor(context, value.resourceId)
        } else {
            value.data
        }
    }

    private fun applyIcon(imageView: ImageView?, tab: TabViewState) {
        if (imageView == null) return
        when {
            tab.isStartPage -> {
                imageView.imageTintList = ColorStateList.valueOf(themeColor(R.attr.tabTextPrimary))
                imageView.setImageResource(R.drawable.ic_home_minimal)
            }
            tab.favicon != null -> {
                imageView.imageTintList = null
                imageView.setImageBitmap(tab.favicon)
            }
            else -> {
                imageView.imageTintList = null
                imageView.setImageBitmap(letterIcon(tab))
            }
        }
    }

    private fun letterIcon(tab: TabViewState): Bitmap {
        val source = tab.title.ifBlank { hostOf(tab.url) }
        val key = source.take(24)
        letterIcons.get(key)?.let { return it }
        val character = source.firstOrNull { it.isLetterOrDigit() } ?: '?'
        val color = try {
            DrawableUtils.characterToColorHash(
                character,
                context.applicationContext as Application
            )
        } catch (e: Exception) {
            Color.DKGRAY
        }
        val size = context.resources.getDimensionPixelSize(R.dimen.material_grid_small_icon)
        val bitmap = DrawableUtils.createRoundedLetterImage(character, size, size, color)
        letterIcons.put(key, bitmap)
        return bitmap
    }

    private fun hostOf(url: String): String = try {
        android.net.Uri.parse(url).host?.removePrefix("www.") ?: url
    } catch (e: Exception) {
        url
    }

    private fun Bitmap.isUsablePreview(): Boolean {
        if (width < 4 || height < 4) return false
        val stepX = maxOf(1, width / 8)
        val stepY = maxOf(1, height / 8)
        var firstColor: Int? = null
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val pixel = getPixel(x, y)
                if (Color.alpha(pixel) < 16) return false
                if (firstColor == null) {
                    firstColor = pixel
                } else if (pixel != firstColor) {
                    return true
                }
                x += stepX
            }
            y += stepY
        }
        val color = firstColor ?: return false
        return Color.red(color) > 10 || Color.green(color) > 10 || Color.blue(color) > 10
    }

    private inner class GroupTabsAdapter : RecyclerView.Adapter<TabViewHolder>() {

        private var items: List<TabViewState> = emptyList()

        fun submit(tabs: List<TabViewState>) {
            items = tabs
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TabViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.tab_list_item, parent, false)
            return TabViewHolder(
                view = view,
                onTabClicked = { position -> openTab(position) },
                onTabClosed = { position -> closeTab(position) },
                onTabMenuClicked = { position, anchor -> showTabMenu(position, anchor) }
            )
        }

        override fun onBindViewHolder(holder: TabViewHolder, position: Int) {
            val tab = items.getOrNull(position) ?: return
            holder.txtTitle?.setTypeface(
                holder.txtTitle.typeface,
                if (tab.isForegroundTab) android.graphics.Typeface.BOLD
                else android.graphics.Typeface.NORMAL
            )
            holder.txtTitle?.text = tab.title.ifBlank {
                tab.url.ifBlank { context.getString(R.string.action_new_tab) }
            }
            applyIcon(holder.favicon, tab)

            val thumbnail = holder.thumbnail
            val preview = tab.thumbnail?.takeIf { it.isUsablePreview() }
            if (thumbnail != null) {
                if (preview != null) {
                    thumbnail.setImageBitmap(preview)
                    thumbnail.visibility = View.VISIBLE
                    holder.placeholderTab?.visibility = View.GONE
                } else {
                    thumbnail.visibility = View.GONE
                    holder.placeholderTab?.visibility = View.VISIBLE
                    holder.placeholderUrl?.text = hostOf(tab.url)
                    applyIcon(holder.placeholderIcon, tab)
                }
            }
        }

        override fun getItemCount() = items.size

        fun tabAt(position: Int): TabViewState? = items.getOrNull(position)

        fun orderedIds(): List<Int> = items.map { it.id }

        fun moveItem(from: Int, to: Int) {
            if (from < 0 || from >= items.size || to < 0 || to >= items.size) return
            val list = items.toMutableList()
            list.add(to, list.removeAt(from))
            items = list
            notifyItemMoved(from, to)
        }

        private fun showTabMenu(position: Int, anchor: View) {
            val tab = items.getOrNull(position) ?: return
            val menu = LayoutInflater.from(context)
                .inflate(R.layout.menu_tab_actions, null, false)
            val popupWidth = context.resources.getDimensionPixelSize(R.dimen.tabs_overflow_width)
            val popup = PopupWindow(
                menu,
                popupWidth,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                true
            )
            popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            popup.elevation = context.resources.displayMetrics.density * 10f
            popup.isOutsideTouchable = true
            popup.isFocusable = true

            menu.findViewById<View>(R.id.tab_menu_group).visibility = View.GONE
            menu.findViewById<View>(R.id.tab_menu_ungroup).visibility = View.VISIBLE
            menu.findViewById<View>(R.id.tab_menu_ungroup).setOnClickListener {
                popup.dismiss()
                manager.allTabs.firstOrNull { it.id == tab.id }?.let { manager.removeFromGroup(it) }
                refresh()
            }
            menu.findViewById<View>(R.id.tab_menu_close).setOnClickListener {
                popup.dismiss()
                val index = manager.allTabs.indexOfFirst { it.id == tab.id }
                if (index >= 0) {
                    uiController.tabCloseClicked(index)
                }
                refresh()
            }
            popup.showAsDropDown(anchor, anchor.width - popupWidth, dp(2))
        }

        private fun openTab(position: Int) {
            val tab = items.getOrNull(position) ?: return
            val index = manager.allTabs.indexOfFirst { it.id == tab.id }
            if (index < 0) return
            dialog.dismiss()
            uiController.tabClicked(index)
        }

        private fun closeTab(position: Int) {
            val tab = items.getOrNull(position) ?: return
            val index = manager.allTabs.indexOfFirst { it.id == tab.id }
            if (index < 0) return
            uiController.tabCloseClicked(index)
            refresh()
        }
    }
}
