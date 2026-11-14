package com.absolute.browser.browser.tabs

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.ItemTouchHelper.*
import androidx.recyclerview.widget.RecyclerView
import com.absolute.browser.R
import com.absolute.browser.browser.TabsView
import com.absolute.browser.controller.UIController
import com.absolute.browser.di.injector
import com.absolute.browser.extensions.inflater
import com.absolute.browser.favicon.FaviconModel
import com.absolute.browser.preference.UserPreferences
import com.absolute.browser.utils.isStartPageUrl
import com.absolute.browser.view.AbsoluteView
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.schedulers.Schedulers
import javax.inject.Inject

/**
 * A view which displays mobile Chrome-style tabs in a 2-column grid [RecyclerView]. Tabs can also
 * be shown as a compact single-column list, filtered by a search query, or narrowed down to the
 * inactive tabs.
 */
class TabsDrawerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
    userPreferences: UserPreferences
) : LinearLayout(context, attrs, defStyleAttr), TabsView {

    private val uiController = context as UIController
    @Inject internal lateinit var faviconModel: FaviconModel

    /** Tabs whose site icon has already been requested during this process. */
    private val faviconRequestedIds = mutableSetOf<Int>()

    private val tabsAdapter = TabsDrawerAdapter(
        uiController,
        userPreferences = userPreferences,
        onChanged = { displayTabs() }
    )
    private val tabList: RecyclerView
    private val gridLayoutManager: GridLayoutManager
    private val tabCountText: TextView
    private val searchTabsInput: EditText
    private val clearSearchTabs: View
    private val inactiveTabsTitle: TextView
    private val inactiveTabsSubtitle: TextView
    private val inactiveTabsBanner: View
    private val gridViewButton: ImageView
    private val emptyText: TextView
    private val tabModeNormal: View
    private val tabModeIncognito: View
    private var isIncognitoMode: Boolean = false

    /** Mode that is currently painted in the list, used to animate only real mode switches. */
    private var displayedIncognitoMode: Boolean? = null

    /** Tab ids for which a background preview capture has already been requested. */
    private val thumbnailRequestedIds = mutableSetOf<Int>()

    private val itemTouchHelper by lazy {
        val simpleItemTouchCallback =
            object : ItemTouchHelper.SimpleCallback(UP or DOWN or START or END, 0) {
                override fun onMove(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder,
                    target: RecyclerView.ViewHolder
                ): Boolean {
                    val from = viewHolder.bindingAdapterPosition
                    val to = target.bindingAdapterPosition
                    if (from != RecyclerView.NO_POSITION && to != RecyclerView.NO_POSITION) {
                        tabsAdapter.onDragMoved(from, to)
                    }
                    return true
                }

                override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                }

                override fun onChildDraw(
                    c: android.graphics.Canvas,
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder,
                    dX: Float,
                    dY: Float,
                    actionState: Int,
                    isCurrentlyActive: Boolean
                ) {
                    super.onChildDraw(
                        c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive
                    )
                    if (isCurrentlyActive) {
                        // The translation jumps when the helper swaps two items, but the card's
                        // on-screen position does not: layout position + translation is smooth.
                        val item = viewHolder.itemView
                        tabsAdapter.onDragPosition(item.left + dX, item.top + dY)
                    }
                }

                override fun onSelectedChanged(
                    viewHolder: RecyclerView.ViewHolder?,
                    actionState: Int
                ) {
                    super.onSelectedChanged(viewHolder, actionState)
                    if (actionState == ACTION_STATE_DRAG) {
                        val position = viewHolder?.bindingAdapterPosition ?: RecyclerView.NO_POSITION
                        if (position != RecyclerView.NO_POSITION) {
                            tabsAdapter.onDragStarted(position)
                        }
                    }
                }

                override fun clearView(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder
                ) {
                    super.clearView(recyclerView, viewHolder)
                    tabsAdapter.onDragFinished()
                }
            }

        ItemTouchHelper(simpleItemTouchCallback)
    }

    init {
        context.injector.inject(this)
        orientation = VERTICAL
        context.inflater.inflate(R.layout.tab_drawer, this, true)

        tabCountText = findViewById(R.id.tab_count_text_drawer)
        searchTabsInput = findViewById(R.id.search_tabs_input)
        clearSearchTabs = findViewById(R.id.clear_search_tabs)
        inactiveTabsTitle = findViewById(R.id.inactive_tabs_title)
        inactiveTabsSubtitle = findViewById(R.id.inactive_tabs_subtitle)
        inactiveTabsBanner = findViewById(R.id.inactive_tabs_banner)
        gridViewButton = findViewById(R.id.grid_view_button)
        emptyText = findViewById(R.id.tabs_empty_text)
        tabModeNormal = findViewById(R.id.tab_mode_normal)
        tabModeIncognito = findViewById(R.id.tab_mode_incognito)

        tabModeNormal.setOnClickListener {
            if (isIncognitoMode) {
                isIncognitoMode = false
                displayTabs()
            }
        }

        tabModeIncognito.setOnClickListener {
            if (!isIncognitoMode) {
                isIncognitoMode = true
                displayTabs()
            }
        }

        gridLayoutManager = GridLayoutManager(context, 2)

        // The search field must never grab focus by itself when the switcher opens; otherwise
        // merely tapping the tab count badge brings up the keyboard.
        isFocusableInTouchMode = true
        searchTabsInput.clearFocus()
        post {
            if (searchTabsInput.text.isNullOrBlank()) {
                searchTabsInput.clearFocus()
                clearFocus()
            }
        }

        tabList = findViewById<RecyclerView>(R.id.tabs_list).apply {
            setLayerType(View.LAYER_TYPE_NONE, null)
            layoutManager = gridLayoutManager
            adapter = tabsAdapter
            setHasFixedSize(true)
        }

        itemTouchHelper.attachToRecyclerView(tabList)

        // New Tab (+) Button
        findViewById<View>(R.id.new_tab_button_chrome)?.setOnClickListener {
            if (isIncognitoMode) {
                // The switcher is showing the incognito tabs, so "+" opens another one.
                uiController.incognitoTabButtonClicked()
            } else {
                uiController.newTabButtonClicked()
            }
        }

        // Search Input Filter
        searchTabsInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString() ?: ""
                tabsAdapter.setFilter(query)
                clearSearchTabs.visibility = if (query.isNotEmpty()) View.VISIBLE else View.GONE
                updateEmptyState()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        clearSearchTabs.setOnClickListener {
            searchTabsInput.setText("")
        }

        // Overflow Menu (⋮)
        findViewById<View>(R.id.more_button_tabs)?.setOnClickListener { view ->
            showPopupMenu(view)
        }

        // Grid / List Layout Toggle
        gridViewButton.setOnClickListener {
            val listMode = tabsAdapter.toggleListMode()
            gridLayoutManager.spanCount = if (listMode) 1 else 2
            gridViewButton.setImageResource(if (listMode) R.drawable.ic_view_list else R.drawable.ic_grid_view)
            updateEmptyState()
        }

        // Inactive Tabs Banner Click
        inactiveTabsBanner.setOnClickListener {
            tabsAdapter.setInactiveOnly(!tabsAdapter.isInactiveOnly)
            displayTabs()
        }
    }

    private fun showPopupMenu(anchorView: View) {
        val menu = context.inflater.inflate(R.layout.menu_tabs_overflow, null, false)
        val popup = PopupWindow(
            menu,
            resources.getDimensionPixelSize(R.dimen.tabs_overflow_width),
            LinearLayout.LayoutParams.WRAP_CONTENT,
            true
        )
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.elevation = resources.displayMetrics.density * 10f
        popup.isOutsideTouchable = true
        popup.isFocusable = true

        menu.findViewById<View>(R.id.menu_new_tab).setOnClickListener {
            popup.dismiss()
            uiController.newTabButtonClicked()
        }
        menu.findViewById<View>(R.id.menu_incognito).setOnClickListener {
            popup.dismiss()
            uiController.incognitoTabButtonClicked()
        }
        menu.findViewById<View>(R.id.menu_merge_tabs)?.setOnClickListener {
            popup.dismiss()
            tabsAdapter.showMergeFromMenu(context)
        }
        menu.findViewById<View>(R.id.menu_close_all).setOnClickListener {
            popup.dismiss()
            uiController.showCloseDialog(0)
        }

        popup.showAsDropDown(anchorView, 0, context.resources.getDimensionPixelSize(R.dimen.tabs_overflow_offset), Gravity.END)
    }

    /**
     * Tabs that have not been opened for a long time. The list is only reported once enough of
     * them have accumulated, so the suggestion does not appear for a single background tab.
     */
    private fun computeInactiveTabs(): List<AbsoluteView> {
        val currentTime = System.currentTimeMillis()
        val inactive = uiController.getTabModel().allTabs.filter {
            !it.isIncognito && !it.isForegroundTab &&
                (currentTime - it.lastAccessTime > INACTIVE_TIMEOUT_MS)
        }
        return if (inactive.size >= MIN_INACTIVE_TABS) inactive else emptyList()
    }

    private fun updateInactiveTabsBanner(inactiveTabs: List<AbsoluteView>) {
        when {
            tabsAdapter.isInactiveOnly -> {
                inactiveTabsBanner.visibility = View.VISIBLE
                inactiveTabsTitle.text = context.getString(R.string.tabs_inactive_title)
                inactiveTabsSubtitle.text = context.getString(R.string.tabs_show_all)
            }
            inactiveTabs.isNotEmpty() -> {
                inactiveTabsBanner.visibility = View.VISIBLE
                inactiveTabsTitle.text = resources.getQuantityString(
                    R.plurals.tabs_inactive_count,
                    inactiveTabs.size,
                    inactiveTabs.size
                )
                inactiveTabsSubtitle.text = context.getString(R.string.tabs_inactive_subtitle)
            }
            else -> inactiveTabsBanner.visibility = View.GONE
        }
    }

    private fun updateEmptyState() {
        val noResults = tabsAdapter.itemCount == 0
        emptyText.visibility = if (noResults) View.VISIBLE else View.GONE
        emptyText.setText(
            if (tabsAdapter.isFiltering()) R.string.tabs_no_results else R.string.tabs_none
        )
    }

    override fun tabAdded() {
        displayTabs()
        if (!tabsAdapter.isFiltering() && !tabsAdapter.isInactiveOnly) {
            tabList.postDelayed({ tabList.smoothScrollToPosition(tabsAdapter.itemCount - 1) }, 300)
        }
    }

    override fun tabRemoved(position: Int) {
        displayTabs()
    }

    override fun tabChanged(position: Int) {
        displayTabs()
    }

    private fun displayTabs() {
        val allTabs = uiController.getTabModel().allTabs
        val normalTabs = allTabs.filter { !it.isIncognito }
        val incognitoTabs = allTabs.filter { it.isIncognito }

        // The header count follows the tabs of the window. A normal window counts the normal
        // tabs, while an incognito window (where every tab is private) counts them all.
        tabCountText.text = (if (uiController.isIncognito()) allTabs.size else normalTabs.size).toString()

        // The incognito mode is only offered while incognito tabs are open, and it becomes the
        // visible list as soon as there is nothing else to show.
        tabModeIncognito.visibility = if (incognitoTabs.isNotEmpty()) View.VISIBLE else View.GONE
        if (incognitoTabs.isEmpty() || normalTabs.isEmpty()) {
            isIncognitoMode = incognitoTabs.isNotEmpty()
        }

        if (isIncognitoMode) {
            tabModeIncognito.setBackgroundResource(R.drawable.bg_tab_mode_active)
            tabModeNormal.background = null
            inactiveTabsBanner.visibility = View.GONE
        } else {
            tabModeNormal.setBackgroundResource(R.drawable.bg_tab_mode_active)
            tabModeIncognito.background = null
            val inactiveTabs = computeInactiveTabs()
            if (tabsAdapter.isInactiveOnly && inactiveTabs.isEmpty()) {
                tabsAdapter.setInactiveOnly(false)
            }
            updateInactiveTabsBanner(inactiveTabs)
        }

        val activeList = if (isIncognitoMode) incognitoTabs else normalTabs
        val inactiveTabs = if (isIncognitoMode) emptyList() else computeInactiveTabs()

        activeList.forEach { tab ->
            if (tab.thumbnail == null && thumbnailRequestedIds.add(tab.id)) {
                tab.requestThumbnailCapture()
            }
            if (tab.favicon == null && !tab.url.isStartPageUrl() && faviconRequestedIds.add(tab.id)) {
                loadTabFavicon(tab)
            }
        }

        // A search started in one mode should not hide the tabs of the other one.
        val modeChanged = displayedIncognitoMode != null && displayedIncognitoMode != isIncognitoMode
        if (modeChanged && !searchTabsInput.text.isNullOrEmpty()) {
            searchTabsInput.setText("")
        }

        tabsAdapter.showTabs(
            activeList.map(AbsoluteView::asTabViewState),
            inactiveTabs.map { it.id }.toSet(),
            uiController.getTabModel().tabGroups().mapNotNull { group ->
                val members = group.tabs.filter { it.isIncognito == isIncognitoMode }
                if (members.isEmpty()) {
                    null
                } else {
                    TabsDrawerAdapter.GroupSummary(
                        id = group.id,
                        title = group.title,
                        colorIndex = group.colorIndex,
                        tabIds = members.map { it.id }
                    )
                }
            }
        )
        updateEmptyState()

        // Only a real mode switch is cross-faded. Re-running the animation for every tab update
        // made the switcher flicker whenever a preview or a title arrived.
        if (displayedIncognitoMode == null) {
            displayedIncognitoMode = isIncognitoMode
        } else if (displayedIncognitoMode != isIncognitoMode) {
            displayedIncognitoMode = isIncognitoMode
            tabList.stopScroll()
            tabList.scrollToPosition(0)
            crossfadeTabs()
        }
    }

    /** Fades the tab grid in from a slight offset whenever the visible mode changes. */
    private fun crossfadeTabs() {
        tabList.animate().cancel()
        tabList.alpha = 0f
        tabList.translationY = MODE_TRANSITION_OFFSET_DP * resources.displayMetrics.density
        tabList.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(MODE_TRANSITION_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    override fun tabsInitialized() {
        displayTabs()
    }

    /** Loads the real site logo for a restored tab and refreshes the switcher when it arrives. */
    private fun loadTabFavicon(tab: AbsoluteView) {
        val requestedUrl = tab.url
        if (!requestedUrl.startsWith("http://") && !requestedUrl.startsWith("https://")) {
            return
        }
        faviconModel.fetchFaviconForUrl(requestedUrl)
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ bitmap ->
                if (bitmap != null && tab.url == requestedUrl) {
                    tab.titleInfo.setFavicon(bitmap)
                    displayTabs()
                }
            }, {
                // A missing icon is not worth surfacing to the user.
            })
    }

    override fun setGoBackEnabled(isEnabled: Boolean) {}

    override fun setGoForwardEnabled(isEnabled: Boolean) {}

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == View.VISIBLE) {
            post {
                if (searchTabsInput.text.isNullOrBlank() && searchTabsInput.hasFocus()) {
                    searchTabsInput.clearFocus()
                    clearFocus()
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE)
                        as? InputMethodManager
                    imm?.hideSoftInputFromWindow(windowToken, 0)
                }
            }
        }
    }

    companion object {
        /**
         * How long a tab has to stay in the background before it is considered inactive. Chrome
         * cleans up tabs after a long period; a few seconds would mark nearly every tab.
         */
        private const val INACTIVE_TIMEOUT_MS = 7L * 24 * 60 * 60 * 1000

        /** At least this many inactive tabs must exist before the suggestion is shown. */
        private const val MIN_INACTIVE_TABS = 2

        /** Duration of the cross-fade between the normal and the incognito tab lists. */
        private const val MODE_TRANSITION_MS = 180L

        /** Small upward slide of the list while the cross-fade runs. */
        private const val MODE_TRANSITION_OFFSET_DP = 12f
    }
}
