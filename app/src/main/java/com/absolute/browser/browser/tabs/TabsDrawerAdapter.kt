package com.absolute.browser.browser.tabs

import android.app.Application
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.core.widget.ImageViewCompat
import com.absolute.browser.AppTheme
import com.absolute.browser.R
import com.absolute.browser.controller.UIController
import com.absolute.browser.extensions.inflater
import com.absolute.browser.preference.UserPreferences
import com.absolute.browser.utils.DrawableUtils
import com.absolute.browser.view.AbsoluteView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * The adapter for the Chrome-style tab switcher. Supports a two-column card grid and a compact
 * single-column list, filtering by title/url, showing only the inactive tabs, and tab groups.
 *
 * A group is rendered as a single card with a preview grid of its tabs. Tapping the card opens a
 * modal panel with the group tabs, matching the Chrome tab group flow.
 */
class TabsDrawerAdapter(
    private val uiController: UIController,
    private val userPreferences: UserPreferences,
    private val onChanged: () -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var allTabs: List<TabViewState> = emptyList()
    private var groups: List<GroupSummary> = emptyList()
    private var entries: List<Entry> = emptyList()
    private var inactiveTabIds: Set<Int> = emptySet()
    private var filterQuery: String = ""

    private val letterIcons = object : android.util.LruCache<String, Bitmap>(64) {}

    private val handler = Handler(Looper.getMainLooper())
    private var recyclerView: RecyclerView? = null

    /** Stable key of the entry the user is currently dragging. */
    private var draggedEntryKey: String? = null
    /** Stable key of the entry under the dragged card while hovering for a merge. */
    private var hoverEntryKey: String? = null
    /** True when the hover animation finished and releasing will merge the entries. */
    private var mergeArmed = false
    private var animatedTarget: View? = null
    private var animatedDragged: View? = null
    private var animatedDragTranslationX = 0f
    private var animatedDragTranslationY = 0f
    private var mergeSignal: Runnable? = null

    /** Last finger position (screen coordinates) while dragging, used to cancel a merge. */
    private var hoverAnchorX = 0f
    private var hoverAnchorY = 0f
    /** Current on-screen position of the dragged card, tracked while the drag is active. */
    private var dragOffsetX = 0f
    private var dragOffsetY = 0f
    private var touchTracking = false
    private val mergeWatchdog = object : Runnable {
        override fun run() {
            if (!touchTracking) return
            checkMovedAwayFromHover()
            handler.postDelayed(this, MERGE_WATCHDOG_MS)
        }
    }

    var isListMode: Boolean = false
        private set

    var isInactiveOnly: Boolean = false
        private set

    fun showTabs(
        tabs: List<TabViewState>,
        inactiveIds: Set<Int>,
        groups: List<GroupSummary> = emptyList()
    ) {
        allTabs = tabs
        inactiveTabIds = inactiveIds
        this.groups = groups
        applyFilter()
    }

    fun setFilter(query: String) {
        filterQuery = query.lowercase().trim()
        applyFilter()
    }

    fun setInactiveOnly(inactiveOnly: Boolean) {
        isInactiveOnly = inactiveOnly
        applyFilter()
    }

    fun toggleListMode(): Boolean {
        isListMode = !isListMode
        notifyDataSetChanged()
        return isListMode
    }

    fun isFiltering(): Boolean = filterQuery.isNotEmpty()

    /** True when merging and grouping actions should be offered. */
    fun canGroupTabs(): Boolean = tabsInCurrentMode().size >= 2 && !isFiltering() && !isInactiveOnly

    /**
     * All tabs of the mode currently shown in the switcher. Normal and incognito tabs are never
     * merged into the same group, so grouping actions only offer tabs of the visible mode.
     */
    private fun tabsInCurrentMode(): List<AbsoluteView> {
        val manager = uiController.getTabModel()
        val incognito = allTabs.firstOrNull()?.let { shown ->
            manager.allTabs.firstOrNull { it.id == shown.id }?.isIncognito
        } ?: false
        return manager.allTabs.filter { it.isIncognito == incognito }
    }

    /** Opens the "merge tabs" picker from the switcher overflow menu. */
    fun showMergeFromMenu(context: Context) {
        if (tabsInCurrentMode().size < 2) {
            Toast.makeText(context, R.string.tab_group_need_two, Toast.LENGTH_SHORT).show()
            return
        }
        showMergeDialog(context, null)
    }

    private fun applyFilter() {
        val oldEntries = entries
        val baseList = if (isInactiveOnly) {
            allTabs.filter { inactiveTabIds.contains(it.id) }
        } else {
            allTabs
        }

        entries = if (filterQuery.isNotEmpty() || isInactiveOnly) {
            // Search and the inactive list work on flat tabs: a group card would hide matches.
            baseList
                .filter { tab ->
                    tab.title.lowercase().contains(filterQuery) ||
                        tab.url.lowercase().contains(filterQuery)
                }
                .map { Entry.Tab(it) }
        } else {
            buildGroupedEntries()
        }

        DiffUtil.calculateDiff(TabEntryDiffCallback(oldEntries, entries)).dispatchUpdatesTo(this)
    }

    private fun buildGroupedEntries(): List<Entry> {
        val groupByTab = mutableMapOf<Int, GroupSummary>()
        groups.forEach { group -> group.tabIds.forEach { groupByTab[it] = group } }

        val result = mutableListOf<Entry>()
        val placedGroups = mutableSetOf<String>()
        for (tab in allTabs) {
            val group = groupByTab[tab.id]
            if (group == null) {
                result.add(Entry.Tab(tab))
                continue
            }
            if (placedGroups.add(group.id)) {
                result.add(Entry.Group(group))
            }
        }
        return result
    }

    private fun toTabId(position: Int): Int? = (entries.getOrNull(position) as? Entry.Tab)?.state?.id

    /**
     * Maps an adapter position back to the index of the tab in the [TabsManager]. The switcher can
     * show only a subset of the tabs (incognito mode, search results, inactive tabs), so the raw
     * adapter position must never be passed to the manager.
     */
    private fun toManagerIndex(position: Int): Int {
        val id = toTabId(position) ?: return -1
        return uiController.getTabModel().allTabs.indexOfFirst { it.id == id }
    }

    override fun getItemViewType(position: Int): Int = when (entries.getOrNull(position)) {
        is Entry.Group -> VIEW_TYPE_GROUP
        else -> if (isListMode) VIEW_TYPE_LIST else VIEW_TYPE_GRID
    }

    override fun onCreateViewHolder(viewGroup: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return if (viewType == VIEW_TYPE_GROUP) {
            val view = viewGroup.context.inflater.inflate(R.layout.tab_group_item, viewGroup, false)
            TabGroupViewHolder(
                view = view,
                onGroupClicked = { position ->
                    (entries.getOrNull(position) as? Entry.Group)?.group?.let(::openGroup)
                },
                onGroupMenuClicked = { position, anchor ->
                    (entries.getOrNull(position) as? Entry.Group)?.group?.let { group ->
                        showGroupActions(anchor, group)
                    }
                },
                onGroupClosed = { position ->
                    (entries.getOrNull(position) as? Entry.Group)?.group?.let(::closeGroup)
                }
            )
        } else {
            val layout = if (viewType == VIEW_TYPE_LIST) {
                R.layout.tab_list_item_compact
            } else {
                R.layout.tab_list_item
            }
            val view = viewGroup.context.inflater.inflate(layout, viewGroup, false)
            TabViewHolder(
                view = view,
                onTabClicked = { position ->
                    toManagerIndex(position).takeIf { it >= 0 }?.let(uiController::tabClicked)
                },
                onTabClosed = { position ->
                    toManagerIndex(position).takeIf { it >= 0 }?.let(uiController::tabCloseClicked)
                },
                onTabMenuClicked = { position, anchor -> showTabMenu(position, anchor) }
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        // A recycled view may still carry the scale/alpha of an interrupted merge animation,
        // which made some cards look smaller than the rest.
        if (entries.getOrNull(position)?.let(::entryKey) != draggedEntryKey) {
            holder.itemView.apply {
                scaleX = 1f
                scaleY = 1f
                alpha = 1f
                translationX = 0f
                translationY = 0f
            }
        }
        when (val entry = entries.getOrNull(position) ?: return) {
            is Entry.Group -> bindGroup(holder as TabGroupViewHolder, entry.group)
            is Entry.Tab -> bindTab(holder as TabViewHolder, entry)
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        holder.itemView.apply {
            scaleX = 1f
            scaleY = 1f
            alpha = 1f
            translationX = 0f
            translationY = 0f
        }
        super.onViewRecycled(holder)
    }

    private fun bindTab(holder: TabViewHolder, entry: Entry.Tab) {
        val web = entry.state
        val themeTextPrimary = themeColor(R.attr.tabTextPrimary)
        val displayTitle = when {
            web.title.isNotBlank() -> web.title
            web.url.isNotBlank() -> web.url
            else -> holder.itemView.context.getString(R.string.action_new_tab)
        }
        if (web.isForegroundTab) {
            holder.txtTitle?.setTypeface(holder.txtTitle.typeface, android.graphics.Typeface.BOLD)
        } else {
            holder.txtTitle?.setTypeface(holder.txtTitle.typeface, android.graphics.Typeface.NORMAL)
        }
        holder.txtTitle?.text = displayTitle

        applyTabIcon(holder.favicon, web, themeTextPrimary)

        val thumbnail = holder.thumbnail
        val preview = web.thumbnail?.takeIf { it.isUsablePreview() }
        if (thumbnail != null) {
            if (preview != null) {
                thumbnail.setImageBitmap(preview)
                thumbnail.visibility = View.VISIBLE
                holder.placeholderTab?.visibility = View.GONE
            } else {
                thumbnail.visibility = View.GONE
                holder.placeholderTab?.visibility = View.VISIBLE
                holder.placeholderUrl?.text = hostOf(web.url)
                applyTabIcon(holder.placeholderIcon, web, themeColor(R.attr.tabTextSecondary))
            }
        }
    }

    private fun bindGroup(holder: TabGroupViewHolder, group: GroupSummary) {
        val context = holder.itemView.context
        val members = group.tabIds.mapNotNull { id -> allTabs.firstOrNull { it.id == id } }
        val count = members.size

        holder.title?.text = if (group.title.isNotBlank()) {
            group.title
        } else {
            context.resources.getQuantityString(R.plurals.tab_group_tabs, count, count)
        }

        // A chosen accent tints the whole card; index 0 keeps the neutral surface.
        val accentIndex = group.colorIndex
        val accent = groupColor(accentIndex)
        val card = holder.layout as? androidx.cardview.widget.CardView
        val neutralCardColor = themeColor(R.attr.tabCardBackground)
        val cardColor = if (accentIndex <= 0) {
            neutralCardColor
        } else {
            blend(accent, neutralCardColor, 0.32f)
        }
        card?.setCardBackgroundColor(cardColor)

        val avatarContainer = holder.icon?.parent as? View
        if (accentIndex <= 0) {
            avatarContainer?.backgroundTintList = ColorStateList.valueOf(GROUP_AVATAR_COLOR)
        } else {
            avatarContainer?.backgroundTintList = ColorStateList.valueOf(0xFFF1F3F4.toInt())
        }
        val cover = members.firstOrNull()
        if (cover == null) {
            holder.icon?.imageTintList = ColorStateList.valueOf(Color.WHITE)
            holder.icon?.setImageResource(R.drawable.ic_tab_stack)
        } else {
            applyGroupAvatar(holder.icon, cover, if (accentIndex <= 0) Color.WHITE else accent)
        }

        // The compact list must match the height of an ordinary tab row.
        val listMode = isListMode
        (holder.layout.layoutParams as? ViewGroup.MarginLayoutParams)?.apply {
            height = dp(context, if (listMode) 68 else 208)
            if (listMode) {
                topMargin = dp(context, 3)
                bottomMargin = dp(context, 3)
                marginStart = dp(context, 4)
                marginEnd = dp(context, 4)
            } else {
                topMargin = dp(context, 6)
                bottomMargin = dp(context, 6)
                marginStart = dp(context, 6)
                marginEnd = dp(context, 6)
            }
        }
        holder.header?.layoutParams = holder.header?.layoutParams?.apply {
            height = if (listMode) ViewGroup.LayoutParams.MATCH_PARENT else dp(context, 54)
        }
        holder.close?.visibility = if (listMode) View.VISIBLE else View.GONE
        (holder.title?.layoutParams as? ViewGroup.MarginLayoutParams)?.marginEnd =
            dp(context, if (listMode) 66 else 36)
        holder.previews?.visibility = if (listMode) View.GONE else View.VISIBLE
        holder.layout.requestLayout()

        if (!listMode) {
            holder.previews?.let { buildPreviews(it, members) }
        }
    }

    /** Builds the 2-column preview grid of at most four member tabs. */
    private fun buildPreviews(container: LinearLayout, members: List<TabViewState>) {
        container.removeAllViews()
        val previewTabs = members.take(MAX_GROUP_PREVIEWS)
        if (previewTabs.isEmpty()) {
            return
        }
        val context = container.context
        val rows = if (previewTabs.size <= 2) 1 else 2
        for (row in 0 until rows) {
            val rowView = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val rowParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                if (rows == 2 && row == 0) {
                    bottomMargin = dp(context, 6)
                }
            }
            for (column in 0 until 2) {
                val index = row * 2 + column
                val tab = previewTabs.getOrNull(index)
                if (tab == null) {
                    // Keep the two-column rhythm when the last row is incomplete.
                    rowView.addView(
                        View(context),
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                    )
                    continue
                }
                val mini = context.inflater.inflate(R.layout.tab_group_mini_item, rowView, false)
                mini.layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    1f
                ).apply {
                    if (column == 0) marginEnd = dp(context, 6)
                }
                applyTabIcon(
                    mini.findViewById<ImageView>(R.id.mini_tab_icon),
                    tab,
                    themeColor(R.attr.tabTextPrimary)
                )
                rowView.addView(mini)
            }
            container.addView(rowView, rowParams)
        }
    }

    private fun openGroup(group: GroupSummary) {
        val context = uiController as? Context ?: return
        TabGroupDialog(context, uiController, group.id) { notifyGroupsChanged() }.show()
    }

    /** Applies the light popup palette when the app is in the light theme. */
    private fun styleMenuForTheme(
        menu: View,
        regularRows: List<Int>,
        dangerRows: List<Int>,
        dividerId: Int?
    ) {
        if (userPreferences.useTheme != AppTheme.LIGHT || uiController.isIncognito()) return

        menu.setBackgroundResource(R.drawable.bg_tabs_overflow_menu_light)
        val regularText = Color.parseColor("#202124")
        val regularIcon = Color.parseColor("#5F6368")
        regularRows.forEach { id ->
            menu.findViewById<View>(id)?.let { applyMenuRowColors(it, regularText, regularIcon) }
        }
        val danger = Color.parseColor("#C5221F")
        dangerRows.forEach { id ->
            menu.findViewById<View>(id)?.let { applyMenuRowColors(it, danger, danger) }
        }
        dividerId?.let { id ->
            menu.findViewById<View>(id)?.setBackgroundColor(Color.parseColor("#E3E3E6"))
        }
    }

    private fun applyMenuRowColors(row: View, textColor: Int, iconColor: Int) {
        if (row !is ViewGroup) return
        for (index in 0 until row.childCount) {
            when (val child = row.getChildAt(index)) {
                is TextView -> child.setTextColor(textColor)
                is ImageView -> ImageViewCompat.setImageTintList(
                    child,
                    ColorStateList.valueOf(iconColor)
                )
            }
        }
    }

    private fun showTabMenu(position: Int, anchor: View) {
        val actualPosition = toManagerIndex(position)
        if (actualPosition < 0) return
        val tab = uiController.getTabModel().allTabs.getOrNull(actualPosition) ?: return
        val context = anchor.context
        val menu = context.inflater.inflate(R.layout.menu_tab_actions, null, false)
        val popupWidth = resources(context).getDimensionPixelSize(R.dimen.tabs_overflow_width)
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

        styleMenuForTheme(
            menu,
            regularRows = listOf(R.id.tab_menu_group, R.id.tab_menu_ungroup),
            dangerRows = listOf(R.id.tab_menu_close),
            dividerId = R.id.tab_menu_divider
        )

        val ungroupRow = menu.findViewById<View>(R.id.tab_menu_ungroup)
        ungroupRow.visibility = if (tab.groupId != null) View.VISIBLE else View.GONE
        menu.findViewById<View>(R.id.tab_menu_group).setOnClickListener {
            popup.dismiss()
            showMergeDialog(context, tab.id)
        }
        ungroupRow.setOnClickListener {
            popup.dismiss()
            uiController.getTabModel().removeFromGroup(tab)
            notifyGroupsChanged()
        }
        menu.findViewById<View>(R.id.tab_menu_close).setOnClickListener {
            popup.dismiss()
            uiController.tabCloseClicked(actualPosition)
        }

        popup.showAsDropDown(anchor, anchor.width - popupWidth, dp(context, 2))
    }

    /** Shows the icon menu with close, rename, ungroup and delete actions for the group. */
    private fun showGroupActions(anchor: View, group: GroupSummary) {
        val context = anchor.context
        val menu = context.inflater.inflate(R.layout.menu_group_actions, null, false)
        val popupWidth = resources(context).getDimensionPixelSize(R.dimen.tabs_overflow_width)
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

        styleMenuForTheme(
            menu,
            regularRows = listOf(
                R.id.group_menu_close,
                R.id.group_menu_rename,
                R.id.group_menu_color,
                R.id.group_menu_ungroup
            ),
            dangerRows = listOf(R.id.group_menu_delete),
            dividerId = null
        )

        menu.findViewById<View>(R.id.group_menu_close).setOnClickListener {
            popup.dismiss()
            closeGroup(group)
        }
        menu.findViewById<View>(R.id.group_menu_rename).setOnClickListener {
            popup.dismiss()
            showRenameGroupDialog(context, group)
        }
        menu.findViewById<View>(R.id.group_menu_color).setOnClickListener {
            popup.dismiss()
            showGroupEditor(context, group)
        }
        menu.findViewById<View>(R.id.group_menu_ungroup).setOnClickListener {
            popup.dismiss()
            uiController.getTabModel().ungroup(group.id)
            notifyGroupsChanged()
        }
        menu.findViewById<View>(R.id.group_menu_delete).setOnClickListener {
            popup.dismiss()
            // Deleting the group also releases the tabs, so no empty card stays behind.
            uiController.getTabModel().ungroup(group.id)
            closeGroup(group)
        }

        popup.showAsDropDown(anchor, anchor.width - popupWidth, dp(context, 2))
    }

    private fun showRenameGroupDialog(context: Context, group: GroupSummary) {
        val input = EditText(context).apply {
            setText(group.title)
            setSelection(group.title.length)
            setHint(R.string.tab_group_default_title)
            setPadding(dp(context, 24), dp(context, 12), dp(context, 24), dp(context, 4))
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.tab_group_rename)
            .setView(input)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_ok) { _, _ ->
                uiController.getTabModel().renameGroup(group.id, input.text.toString())
                notifyGroupsChanged()
            }
            .show()
    }

    private fun showGroupEditor(context: Context, group: GroupSummary) {
        GroupEditDialog.show(
            context,
            context.getString(R.string.group_edit_title_edit),
            group.title,
            group.colorIndex
        ) { name, colorIndex ->
            val manager = uiController.getTabModel()
            manager.renameGroup(group.id, name)
            manager.setGroupColor(group.id, colorIndex)
            notifyGroupsChanged()
        }
    }

    private fun showAddTabsDialog(context: Context, group: GroupSummary) {
        val members = group.tabIds.toSet()
        val candidates = tabsInCurrentMode().filter { it.id !in members }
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
                    uiController.getTabModel().addToGroup(group.id, selected)
                    notifyGroupsChanged()
                }
            }
            .show()
    }

    /**
     * Creates a group from the tabs selected in a multi-choice dialog. The [preselectedId] tab is
     * checked by default, so the action works from a single tab's context menu as well.
     */
    private fun showMergeDialog(context: Context, preselectedId: Int?) {
        val tabs = tabsInCurrentMode()
        if (tabs.size < 2) {
            Toast.makeText(context, R.string.tab_group_need_two, Toast.LENGTH_SHORT).show()
            return
        }
        val labels = tabs.map { tab ->
            val title = tab.title.ifBlank { tab.url.ifBlank { context.getString(R.string.action_new_tab) } }
            if (tab.groupId != null) "$title  •  ${tab.groupTitle}" else title
        }.toTypedArray()
        val checked = BooleanArray(tabs.size) { tabs[it].id == preselectedId }

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.tab_group_merge_title)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_ok, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val selected = tabs.filterIndexed { index, _ -> checked[index] }
                if (selected.size < 2) {
                    Toast.makeText(context, R.string.tab_group_need_two, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                dialog.dismiss()
                // The name is optional: leaving it empty keeps the default "N tabs" title.
                GroupEditDialog.show(
                    context,
                    context.getString(R.string.group_edit_title_new),
                    "",
                    0
                ) { name, colorIndex ->
                    uiController.getTabModel().createGroup(selected, name, colorIndex)
                    notifyGroupsChanged()
                }
            }
        }
        dialog.show()
    }

    private fun closeGroup(group: GroupSummary) {
        val manager = uiController.getTabModel()
        val ids = group.tabIds.toSet()
        val positions = manager.allTabs
            .mapIndexedNotNull { index, tab -> index.takeIf { tab.id in ids } }
            .sortedDescending()
        positions.forEach { uiController.tabCloseClicked(it) }
        notifyGroupsChanged()
    }

    private fun notifyGroupsChanged() {
        onChanged()
    }

    private fun applyTabIcon(imageView: ImageView?, tab: TabViewState, tint: Int) {
        if (imageView == null) return
        when {
            tab.isStartPage -> {
                imageView.imageTintList = ColorStateList.valueOf(tint)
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

    private fun applyGroupAvatar(imageView: ImageView?, tab: TabViewState, fallbackTint: Int = Color.WHITE) {
        if (imageView == null) return
        when {
            tab.isStartPage -> {
                imageView.imageTintList = ColorStateList.valueOf(fallbackTint)
                imageView.setImageResource(R.drawable.ic_home_minimal)
            }
            tab.favicon != null -> {
                imageView.imageTintList = null
                imageView.setImageBitmap(tab.favicon)
            }
            else -> {
                imageView.imageTintList = ColorStateList.valueOf(fallbackTint)
                imageView.setImageResource(R.drawable.ic_tab_stack)
            }
        }
    }

    /** Mixes [color] over [base] by [ratio] (0..1). */
    private fun blend(color: Int, base: Int, ratio: Float): Int {
        fun channel(c: Int, shift: Int) = (c shr shift) and 0xFF
        fun mix(c: Int, b: Int) = (c * ratio + b * (1f - ratio)).toInt().coerceIn(0, 255)
        return Color.argb(
            0xFF,
            mix(channel(color, 16), channel(base, 16)),
            mix(channel(color, 8), channel(base, 8)),
            mix(channel(color, 0), channel(base, 0))
        )
    }

    private fun groupColor(colorIndex: Int): Int =
        GROUP_COLORS[((colorIndex % GROUP_COLORS.size) + GROUP_COLORS.size) % GROUP_COLORS.size]

    private fun letterIcon(tab: TabViewState): Bitmap {
        val source = tab.title.ifBlank { hostOf(tab.url) }
        val key = source.take(24)
        letterIcons.get(key)?.let { return it }
        val context = uiController as Context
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

    /**
     * A captured GeckoView preview can be fully transparent when the surface cannot be drawn into
     * a bitmap. Treat those as missing and show the fallback instead.
     *
     * A single flat color is still a valid preview: many pages are (almost) plain white, and
     * rejecting them made the tab cards lose their content from time to time.
     */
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
        // A completely black frame is what an empty compositor surface usually returns.
        val color = firstColor ?: return false
        return Color.red(color) > 10 || Color.green(color) > 10 || Color.blue(color) > 10
    }

    private fun hostOf(url: String): String = try {
        android.net.Uri.parse(url).host?.removePrefix("www.") ?: url
    } catch (e: Exception) {
        url
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    /** Resolves a theme color attribute of the activity theme. */
    private fun themeColor(attr: Int): Int {
        val context = uiController as Context
        val value = android.util.TypedValue()
        context.theme.resolveAttribute(attr, value, true)
        return if (value.resourceId != 0) {
            androidx.core.content.ContextCompat.getColor(context, value.resourceId)
        } else {
            value.data
        }
    }

    private fun resources(context: Context) = context.resources

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        this.recyclerView = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        clearMergeCandidate()
        touchTracking = false
        handler.removeCallbacks(mergeWatchdog)
        this.recyclerView = null
        super.onDetachedFromRecyclerView(recyclerView)
    }

    /** Remembers the entry that started being dragged. */
    fun onDragStarted(position: Int) {
        clearMergeCandidate()
        draggedEntryKey = entryKey(entries.getOrNull(position))
        dragOffsetX = 0f
        dragOffsetY = 0f
        touchTracking = true
        handler.removeCallbacks(mergeWatchdog)
        handler.postDelayed(mergeWatchdog, MERGE_WATCHDOG_MS)
    }

    /**
     * Moves the dragged entry and, when it stays over another entry long enough, arms the merge
     * animation. Releasing during the animation merges the entries instead of only reordering.
     */
    fun onDragMoved(from: Int, to: Int) {
        if (isFiltering() || isInactiveOnly) return
        if (from < 0 || from >= entries.size || to < 0 || to >= entries.size) return
        // Moving again after the merge animation armed means the user changed their mind, so the
        // cards are only reordered instead of merged.
        if (mergeArmed) {
            resetMergeAnimation()
            hoverEntryKey = null
        }
        // The key must be captured before the list is reordered, while `to` still points at the
        // entry the dragged card is hovering above.
        val targetKey = entryKey(entries.getOrNull(to))
        moveItemInternal(from, to)
        val dragKey = draggedEntryKey ?: return
        if (targetKey == null) {
            clearMergeCandidate()
            return
        }
        // After ItemTouchHelper swaps the items, the card under the finger is the dragged one.
        // Keep the previous hover target in that case: the pending dwell timer is not restarted
        // here, so simply resting still arms the merge.
        if (targetKey == dragKey) {
            return
        }
        if (targetKey != hoverEntryKey) {
            resetMergeAnimation()
            hoverEntryKey = targetKey
            hoverAnchorX = dragOffsetX
            hoverAnchorY = dragOffsetY
        }
        scheduleMergeSignal()
    }

    /** Called when the drag ends. Applies the pending merge, if the animation had been armed. */
    fun onDragFinished() {
        // A release far away from where the card hovered means the user carried it off instead of
        // merging, even if the animation had already started.
        val movedAway = hoverEntryKey != null && run {
            val dx = dragOffsetX - hoverAnchorX
            val dy = dragOffsetY - hoverAnchorY
            val threshold = dp(uiController as Context, MERGE_MOVE_AWAY_DP).toFloat()
            dx * dx + dy * dy > threshold * threshold
        }
        val shouldMerge = mergeArmed && !movedAway
        android.util.Log.d(
            "TABDRAG",
            "finish armed=$mergeArmed movedAway=$movedAway pos=($dragOffsetX,$dragOffsetY) " +
                "anchor=($hoverAnchorX,$hoverAnchorY) drag=$draggedEntryKey target=$hoverEntryKey"
        )
        val dragKey = draggedEntryKey
        val targetKey = hoverEntryKey
        touchTracking = false
        handler.removeCallbacks(mergeWatchdog)
        clearMergeCandidate()
        draggedEntryKey = null
        if (!shouldMerge || dragKey == null || targetKey == null) return
        if (targetKey == dragKey) return
        if (mergeEntries(dragKey, targetKey)) {
            // Refresh on the next loop so the drag animation is fully finished first.
            handler.post { notifyGroupsChanged() }
        }
    }

    /**
     * Cancels the merge animation as soon as the finger leaves the entry it was hovering, so a
     * card that was simply carried away is reordered instead of merged.
     */
    private fun checkMovedAwayFromHover() {
        if (hoverEntryKey == null) return
        val dx = dragOffsetX - hoverAnchorX
        val dy = dragOffsetY - hoverAnchorY
        val threshold = dp(uiController as Context, MERGE_MOVE_AWAY_DP).toFloat()
        if (dx * dx + dy * dy > threshold * threshold) {
            resetMergeAnimation()
            hoverEntryKey = null
        }
    }

    /**
     * Tracks the on-screen position of the dragged card, so a merge can be cancelled when the card
     * is carried away from the entry it was hovering.
     */
    fun onDragPosition(x: Float, y: Float) {
        dragOffsetX = x
        dragOffsetY = y
        // Checked on every frame, so a merge is cancelled immediately when the card is carried
        // away instead of waiting for the next watchdog tick.
        checkMovedAwayFromHover()
    }

    private fun scheduleMergeSignal() {
        mergeSignal?.let(handler::removeCallbacks)
        val signal = Runnable { armMergeAnimation() }
        mergeSignal = signal
        handler.postDelayed(signal, MERGE_DWELL_MS)
    }

    private fun armMergeAnimation() {
        mergeSignal = null
        val targetKey = hoverEntryKey ?: return
        val rv = recyclerView ?: return
        val targetPosition = entries.indexOfFirst { entryKey(it) == targetKey }
        if (targetPosition < 0) return
        val targetView = rv.findViewHolderForAdapterPosition(targetPosition)?.itemView ?: return
        mergeArmed = true
        animatedTarget = targetView
        // The target "opens up" a little, as if it is ready to absorb another card.
        targetView.animate()
            .scaleX(0.94f).scaleY(0.94f).alpha(0.85f)
            .setDuration(180L)
            .start()
        val dragPosition = entries.indexOfFirst { entryKey(it) == draggedEntryKey }
        if (dragPosition >= 0) {
            rv.findViewHolderForAdapterPosition(dragPosition)?.itemView?.let { dragged ->
                animatedDragged = dragged
                // Capture the drag offset so the card can be returned to it when the user keeps
                // moving and the merge is cancelled.
                animatedDragTranslationX = dragged.translationX
                animatedDragTranslationY = dragged.translationY
                // Move the dragged card towards the centre of the target and shrink it, so the two
                // cards visibly overlap like a small stack while the merge is armed.
                val dx = (targetView.x + targetView.width / 2f) -
                    (dragged.x + dragged.width / 2f)
                val dy = (targetView.y + targetView.height / 2f) -
                    (dragged.y + dragged.height / 2f)
                dragged.animate()
                    .translationX(animatedDragTranslationX + dx * 0.55f)
                    .translationY(animatedDragTranslationY + dy * 0.55f)
                    .scaleX(0.7f).scaleY(0.7f).alpha(0.8f)
                    .setDuration(200L)
                    .start()
            }
        }
    }

    private fun resetMergeAnimation() {
        mergeSignal?.let(handler::removeCallbacks)
        mergeSignal = null
        mergeArmed = false
        animatedTarget?.animate()
            ?.scaleX(1f)?.scaleY(1f)?.alpha(1f)
            ?.setDuration(120L)
            ?.start()
        animatedDragged?.animate()
            ?.translationX(animatedDragTranslationX)
            ?.translationY(animatedDragTranslationY)
            ?.scaleX(1f)?.scaleY(1f)?.alpha(1f)
            ?.setDuration(120L)
            ?.start()
        animatedTarget = null
        animatedDragged = null
    }

    private fun clearMergeCandidate() {
        resetMergeAnimation()
        hoverEntryKey = null
    }

    private fun entryKey(entry: Entry?): String? = when (entry) {
        is Entry.Tab -> "t:${entry.state.id}"
        is Entry.Group -> "g:${entry.group.id}"
        else -> null
    }

    private fun moveItemInternal(from: Int, to: Int) {
        if (from < 0 || from >= entries.size || to < 0 || to >= entries.size) return
        val oldList = entries.toMutableList()
        val moved = oldList.removeAt(from)
        oldList.add(to, moved)
        entries = oldList

        // Flatten the top-level entries back into tab order. A group contributes all of its tabs
        // in one contiguous block, so dragging a group moves the whole group.
        val orderedIds = oldList.flatMap { entry ->
            when (entry) {
                is Entry.Tab -> listOf(entry.state.id)
                is Entry.Group -> entry.group.tabIds
            }
        }
        uiController.getTabModel().reorderTabs(orderedIds)
        val tabsById = allTabs.associateBy { it.id }
        allTabs = orderedIds.mapNotNull { tabsById[it] }
        notifyItemMoved(from, to)
    }

    /** Merges the dragged and target entries into a single group. */
    private fun mergeEntries(dragKey: String, targetKey: String): Boolean {
        if (dragKey == targetKey) return false
        val manager = uiController.getTabModel()
        val draggedTabs = tabsForKey(dragKey)
        val targetTabs = tabsForKey(targetKey)
        if (draggedTabs.isEmpty() || targetTabs.isEmpty()) return false

        val targetGroupId = targetTabs.first().groupId
        val draggedGroupId = draggedTabs.first().groupId
        when {
            // Both entries are already members of the same group; nothing to merge.
            targetGroupId != null && targetGroupId == draggedGroupId -> return false
            targetGroupId != null -> manager.addToGroup(targetGroupId, draggedTabs)
            draggedGroupId != null -> manager.addToGroup(draggedGroupId, targetTabs)
            else -> manager.createGroup(draggedTabs + targetTabs)
        }
        return true
    }

    private fun tabsForKey(key: String): List<com.absolute.browser.view.AbsoluteView> {
        val manager = uiController.getTabModel()
        return when {
            key.startsWith("t:") -> {
                val id = key.removePrefix("t:").toIntOrNull() ?: return emptyList()
                manager.allTabs.filter { it.id == id }
            }
            key.startsWith("g:") -> {
                val id = key.removePrefix("g:")
                manager.tabGroups().firstOrNull { it.id == id }?.tabs ?: emptyList()
            }
            else -> emptyList()
        }
    }

    fun moveItem(from: Int, to: Int) = moveItemInternal(from, to)

    override fun getItemCount() = entries.size

    /** A lightweight description of a group, produced by [com.absolute.browser.browser.TabsManager]. */
    data class GroupSummary(
        val id: String,
        val title: String,
        val colorIndex: Int,
        val tabIds: List<Int>
    )

    private sealed class Entry {
        data class Tab(val state: TabViewState) : Entry()
        data class Group(val group: GroupSummary) : Entry()
    }

    private class TabEntryDiffCallback(
        private val oldList: List<Entry>,
        private val newList: List<Entry>
    ) : DiffUtil.Callback() {
        override fun getOldListSize() = oldList.size

        override fun getNewListSize() = newList.size

        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
            val old = oldList[oldItemPosition]
            val new = newList[newItemPosition]
            return when {
                old is Entry.Tab && new is Entry.Tab -> old.state.id == new.state.id
                old is Entry.Group && new is Entry.Group -> old.group.id == new.group.id
                else -> false
            }
        }

        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
            oldList[oldItemPosition] == newList[newItemPosition]
    }

    companion object {
        private const val VIEW_TYPE_GRID = 0
        private const val VIEW_TYPE_LIST = 1
        private const val VIEW_TYPE_GROUP = 2
        private const val MAX_GROUP_PREVIEWS = 4

        /** Neutral color of the circular group avatar. */
        private const val GROUP_AVATAR_COLOR = 0xFF5F6368.toInt()

        /** How long a dragged card must rest over another one before the merge animation arms. */
        private const val MERGE_DWELL_MS = 650L

        /** How often the finger position is checked while a merge is pending. */
        private const val MERGE_WATCHDOG_MS = 70L

        /** Distance the finger may travel before a pending merge is cancelled. */
        private const val MERGE_MOVE_AWAY_DP = 40

        /** Accent colors used by group cards when a color has been chosen. */
        val GROUP_COLORS = intArrayOf(
            0xFFE8EAED.toInt(),
            0xFF8AB4F8.toInt(),
            0xFFF28B82.toInt(),
            0xFFFDD663.toInt(),
            0xFF81C995.toInt(),
            0xFFFF8BCB.toInt(),
            0xFFB388FF.toInt(),
            0xFF78D9EC.toInt(),
            0xFFFCAD70.toInt()
        )
    }
}
