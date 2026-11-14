package com.absolute.browser.browser

import android.app.Activity
import android.app.Application
import android.app.SearchManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.webkit.URLUtil
import com.absolute.browser.R
import com.absolute.browser.di.DatabaseScheduler
import com.absolute.browser.di.DiskScheduler
import com.absolute.browser.di.MainScheduler
import com.absolute.browser.log.Logger
import com.absolute.browser.preference.UserPreferences
import com.absolute.browser.search.SearchEngineProvider
import com.absolute.browser.utils.*
import com.absolute.browser.view.*
import io.reactivex.Maybe
import io.reactivex.Observable
import io.reactivex.Scheduler
import io.reactivex.Single
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import javax.inject.Inject

/**
 * A manager singleton that holds all the [AbsoluteView] and tracks the current tab. It handles
 * creation, deletion, restoration, state saving, and switching of tabs.
 */
class TabsManager @Inject constructor(
    private val application: Application,
    private val searchEngineProvider: SearchEngineProvider,
    @DatabaseScheduler private val databaseScheduler: Scheduler,
    @DiskScheduler private val diskScheduler: Scheduler,
    @MainScheduler private val mainScheduler: Scheduler,
    private val homePageInitializer: HomePageInitializer,
    private val incognitoPageInitializer: IncognitoPageInitializer,
    private val bookmarkPageInitializer: BookmarkPageInitializer,
    private val historyPageInitializer: HistoryPageInitializer,
    private val downloadPageInitializer: DownloadPageInitializer,
    private val logger: Logger,
    private val userPreferences: UserPreferences
) {

    private val tabList = arrayListOf<AbsoluteView>()

    /** Counter used to number newly created groups. */
    private var groupCounter = 0

    /** Last preview version written to disk, keyed by tab id and position. */
    private val savedPreviewVersions = mutableMapOf<String, Long>()

    /**
     * Return the current [AbsoluteView] or null if no current tab has been set.
     *
     * @return a [AbsoluteView] or null if there is no current tab.
     */
    var currentTab: AbsoluteView? = null
        private set

    private var tabNumberListeners = emptySet<(Int) -> Unit>()

    private var isInitialized = false
    private var postInitializationWorkList = emptyList<() -> Unit>()

    /**
     * Adds a listener to be notified when the number of tabs changes.
     */
    fun addTabNumberChangedListener(listener: ((Int) -> Unit)) {
        tabNumberListeners = tabNumberListeners + listener
    }

    /**
     * Cancels any pending work that was scheduled to run after initialization.
     */
    fun cancelPendingWork() {
        postInitializationWorkList = emptyList()
    }

    /**
     * Executes the [runnable] after the manager has been initialized.
     */
    fun doAfterInitialization(runnable: () -> Unit) {
        if (isInitialized) {
            runnable()
        } else {
            postInitializationWorkList = postInitializationWorkList + runnable
        }
    }

    private fun finishInitialization() {
        isInitialized = true
        for (tab in tabList) {
            if(!tab.isForegroundTab && !userPreferences.allTabs){
                tab.stopLoading()
            }
        }

        for (runnable in postInitializationWorkList) {
            runnable()
        }
    }

    /**
     * Initialize the state of the [TabsManager] based on previous state of the browser and with the
     * new provided [intent] and emit the last tab that should be displayed. By default operates on
     * a background scheduler and emits on the foreground scheduler.
     */
    fun initializeTabs(activity: Activity, intent: Intent?, incognito: Boolean): Single<AbsoluteView> =
        Single
            .just(Option.fromNullable(
                if (intent?.action == Intent.ACTION_WEB_SEARCH) {
                    extractSearchFromIntent(intent)
                } else {
                    intent?.dataString
                }
            ))
            .doOnSuccess { shutdown() }
            .subscribeOn(mainScheduler)
            .observeOn(databaseScheduler)
            .flatMapObservable {
                return@flatMapObservable if (incognito) {
                    initializeIncognitoMode(it.value())
                } else {
                    initializeRegularMode(it.value(), activity)
                }
            }
            .observeOn(mainScheduler)
            .map { newTab(activity, it, incognito) }
            .lastOrError()
            .doAfterSuccess { finishInitialization() }

    /**
     * Returns an [Observable] that emits the [TabInitializer] for incognito mode.
     */
    private fun initializeIncognitoMode(initialUrl: String?): Observable<TabInitializer> =
        Observable.fromCallable {
            return@fromCallable initialUrl?.let(::UrlInitializer) ?: incognitoPageInitializer
        }

    /**
     * Returns an [Observable] that emits the [TabInitializer] for normal operation mode.
     */
    private fun initializeRegularMode(initialUrl: String?, activity: Activity): Observable<TabInitializer> =
        restorePreviousTabs()
            .concatWith(Maybe.fromCallable<TabInitializer> {
                return@fromCallable initialUrl?.let {
                    if (URLUtil.isFileUrl(it)) {
                        PermissionInitializer(it, activity, homePageInitializer)
                    } else {
                        UrlInitializer(it)
                    }
                }
            })
            .defaultIfEmpty(homePageInitializer)

    /**
     * Returns the URL for a search [Intent]. If the query is empty, then a null URL will be
     * returned.
     */
    fun extractSearchFromIntent(intent: Intent): String? {
        val query = intent.getStringExtra(SearchManager.QUERY)
        val searchUrl = "${searchEngineProvider.provideSearchEngine().queryUrl}$QUERY_PLACE_HOLDER"

        return if (query?.isNotBlank() == true) {
            smartUrlFilter(query, true, searchUrl)
        } else {
            null
        }
    }

    /**
     * Returns an observable that emits the [TabInitializer] for each previously opened tab as
     * saved on disk. Can potentially be empty.
     */
    private fun restorePreviousTabs(): Observable<TabInitializer> = readSavedStateFromDisk()
        .map { bundle ->
            val initializer = bundle.getString(URL_KEY)?.let { url ->
                when {
                    url.isBookmarkUrl() -> bookmarkPageInitializer
                    url.isDownloadsUrl() -> downloadPageInitializer
                    url.isStartPageUrl() -> homePageInitializer
                    url.isHistoryUrl() -> historyPageInitializer
                    else -> UrlInitializer(url)
                }
            } ?: BundleInitializer(bundle)
            RestoredTabInitializer(initializer, bundle)
        }


    /**
     * Method used to resume all the tabs in the browser. This is necessary because we cannot pause
     * the WebView when the application is open currently due to a bug in the WebView, where calling
     * onResume doesn't consistently resume it.
     */
    fun resumeAll() {
        currentTab?.resumeTimers()
        for (tab in tabList) {
            tab.onResume()
            tab.initializePreferences()
        }
    }

    /**
     * Method used to pause all the tabs in the browser. This is necessary because we cannot pause
     * the WebView when the application is open currently due to a bug in the WebView, where calling
     * onResume doesn't consistently resume it.
     */
    fun pauseAll() {
        currentTab?.pauseTimers()
        tabList.forEach(AbsoluteView::onPause)
    }

    /**
     * Return the tab at the given position in tabs list, or null if position is not in tabs list
     * range.
     *
     * @param position the index in tabs list
     * @return the corespondent [AbsoluteView], or null if the index is invalid
     */
    fun getTabAtPosition(position: Int): AbsoluteView? =
        if (position < 0 || position >= tabList.size) {
            null
        } else {
            tabList[position]
        }

    val allTabs: List<AbsoluteView>
        get() = tabList

    /**
     * A named set of tabs shown as a single card in the tab switcher.
     *
     * @param id Stable identifier shared by all member tabs.
     * @param title User visible name of the group.
     * @param colorIndex Index into the group accent palette.
     * @param tabs Member tabs in the order they appear in the switcher.
     */
    data class TabGroup(
        val id: String,
        val title: String,
        val colorIndex: Int,
        val tabs: List<AbsoluteView>
    )

    /**
     * Returns all groups in the order their first tab appears in the tab list.
     */
    fun tabGroups(): List<TabGroup> = tabList
        .asSequence()
        .filter { it.groupId != null }
        .groupBy { it.groupId!! }
        .map { (id, tabs) ->
            val first = tabs.first()
            TabGroup(
                id = id,
                title = first.groupTitle ?: "",
                colorIndex = first.groupColorIndex,
                tabs = tabs
            )
        }

    /**
     * Returns the group the [tab] belongs to, or null when it is not grouped.
     */
    fun groupOf(tab: AbsoluteView): TabGroup? = tab.groupId?.let { id ->
        tabGroups().firstOrNull { it.id == id }
    }

    /**
     * Creates a new group from the [tabs]. Tabs that already belong to another group are moved
     * into the new one.
     *
     * @return the new group or null when fewer than two tabs were supplied.
     */
    fun createGroup(
        tabs: List<AbsoluteView>,
        title: String? = null,
        colorIndex: Int = 0
    ): TabGroup? {
        val candidates = tabs.distinct().filter { tabList.contains(it) }
        // A group must not mix incognito and normal tabs: the switcher lists them separately.
        val incognito = candidates.firstOrNull()?.isIncognito ?: return null
        val members = candidates.filter { it.isIncognito == incognito }
        if (members.size < 2) {
            return null
        }
        val id = UUID.randomUUID().toString()
        val groupTitle = title?.takeIf { it.isNotBlank() } ?: ""
        val accent = if (colorIndex < 0) 0 else colorIndex

        members.forEach { tab ->
            tab.groupId = id
            tab.groupTitle = groupTitle
            tab.groupColorIndex = accent
        }

        return TabGroup(id, groupTitle, accent, members)
    }

    /**
     * Adds [tabs] to an existing group. Tabs already in another group are moved.
     */
    fun addToGroup(groupId: String, tabs: List<AbsoluteView>) {
        val group = tabGroups().firstOrNull { it.id == groupId } ?: return
        val incognito = group.tabs.firstOrNull()?.isIncognito ?: return
        tabs.distinct()
            .filter { tabList.contains(it) && it.isIncognito == incognito }
            .forEach { tab ->
                tab.groupId = group.id
                tab.groupTitle = group.title
                tab.groupColorIndex = group.colorIndex
            }
    }

    /**
     * Removes a single tab from its group. Other members keep the group alive.
     */
    fun removeFromGroup(tab: AbsoluteView) {
        tab.groupId = null
        tab.groupTitle = null
        tab.groupColorIndex = 0
    }

    /**
     * Renames the group. Every member tab stores the title so it is saved with the tab state.
     */
    fun renameGroup(groupId: String, title: String) {
        val cleaned = title.trim()
        tabList.filter { it.groupId == groupId }.forEach { it.groupTitle = cleaned }
    }

    /**
     * Colors the group. Group members share the accent index, so the card can be painted.
     */
    fun setGroupColor(groupId: String, colorIndex: Int) {
        val accent = if (colorIndex < 0) 0 else colorIndex
        tabList.filter { it.groupId == groupId }.forEach { it.groupColorIndex = accent }
    }

    /**
     * Reorders the tabs of [groupId] without moving them relative to the surrounding tabs.
     */
    fun reorderGroupTabs(groupId: String, orderedIds: List<Int>) {
        val members = tabList.filter { it.groupId == groupId }
        if (members.isEmpty() || members.size != orderedIds.size) {
            return
        }
        val byId = members.associateBy { it.id }
        val reordered = orderedIds.mapNotNull { byId[it] }
        if (reordered.size != members.size) {
            return
        }
        val firstIndex = tabList.indexOfFirst { it.groupId == groupId }
        if (firstIndex < 0) {
            return
        }
        tabList.removeAll(members)
        tabList.addAll(firstIndex.coerceAtMost(tabList.size), reordered)
    }

    /**
     * Dissolves the group while keeping all of its tabs open.
     */
    fun ungroup(groupId: String) {
        tabList.filter { it.groupId == groupId }.forEach { tab ->
            tab.groupId = null
            tab.groupTitle = null
            tab.groupColorIndex = 0
        }
    }

    /**
     * Shutdown the manager. This destroys all tabs and clears the references to those tabs. Current
     * tab is also released for garbage collection.
     */
    fun shutdown() {
        repeat(tabList.size) { deleteTab(0) }
        isInitialized = false
        currentTab = null
    }

    /**
     * The current number of tabs in the manager.
     *
     * @return the number of tabs in the list.
     */
    fun size(): Int = tabList.size

    /**
     * The index of the last tab in the manager.
     *
     * @return the last tab in the list or -1 if there are no tabs.
     */
    fun last(): Int = tabList.size - 1


    /**
     * The last tab in the tab manager.
     *
     * @return the last tab, or null if there are no tabs.
     */
    fun lastTab(): AbsoluteView? = tabList.lastOrNull()

    /**
     * Create and return a new tab. The tab is automatically added to the tabs list.
     *
     * @param activity the activity needed to create the tab.
     * @param tabInitializer the initializer to run on the tab after it's been created.
     * @param isIncognito whether the tab is an incognito tab or not.
     * @return a valid initialized tab.
     */
    fun newTab(
        activity: Activity,
        tabInitializer: TabInitializer,
        isIncognito: Boolean
    ): AbsoluteView {
        logger.log(TAG, "New tab")
        val tab = AbsoluteView(
            activity,
            tabInitializer,
            isIncognito,
            homePageInitializer,
            incognitoPageInitializer,
            bookmarkPageInitializer,
            downloadPageInitializer,
            historyPageInitializer,
            logger
        )
        (tabInitializer as? RestoredTabInitializer)?.applyTo(tab)
        tabList.add(tab)
        tabNumberListeners.forEach { it(size()) }
        return tab
    }

    /**
     * Create and return a new tab at a specific position. The tab is automatically added to the tabs list.
     *
     * @param activity the activity needed to create the tab.
     * @param tabInitializer the initializer to run on the tab after it's been created.
     * @param isIncognito whether the tab is an incognito tab or not.
     * @return a valid initialized tab.
     */
    fun newTabAtPosition(
            activity: Activity,
            tabInitializer: TabInitializer,
            isIncognito: Boolean,
            index: Int
    ): AbsoluteView {
        logger.log(TAG, "New tab")
        val tab = AbsoluteView(
                activity,
                tabInitializer,
                isIncognito,
                homePageInitializer,
                incognitoPageInitializer,
                bookmarkPageInitializer,
                downloadPageInitializer,
                historyPageInitializer,
                logger
        )
        (tabInitializer as? RestoredTabInitializer)?.applyTo(tab)
        tabList.add(index, tab)
        tabNumberListeners.forEach { it(size()) }
        return tab
    }

    /**
     * Removes a tab from the list and destroys the tab. If the tab removed is the current tab, the
     * reference to the current tab will be nullified.
     *
     * @param position The position of the tab to remove.
     */
    private fun removeTab(position: Int) {
        if (position >= tabList.size) {
            return
        }
        val tab = tabList.removeAt(position)
        if (currentTab == tab) {
            currentTab = null
        }
        tab.onDestroy()
    }

    fun moveTab(from: Int, to: Int){
        val tab = tabList.get(from)
        tabList.removeAt(from)
        tabList.add(to, tab)

    }

    /**
     * Deletes a tab from the manager. If the tab being deleted is the current tab, this method will
     * switch the current tab to a new valid tab.
     *
     * @param position the position of the tab to delete.
     * @return returns true if the current tab was deleted, false otherwise.
     */
    fun deleteTab(position: Int): Boolean {
        logger.log(TAG, "Delete tab: $position")
        val currentTab = currentTab
        val current = positionOf(currentTab)

        if (current == position) {
            when {
                size() == 1 -> this.currentTab = null
                current < size() - 1 -> switchToTab(current + 1)
                else -> switchToTab(current - 1)
            }
        }

        removeTab(position)
        tabNumberListeners.forEach { it(size()) }
        return current == position
    }

    /**
     * Return the position of the given tab.
     *
     * @param tab the tab to look for.
     * @return the position of the tab or -1 if the tab is not in the list.
     */
    fun positionOf(tab: AbsoluteView?): Int = tabList.indexOf(tab)

    /**
     * Reorders the tabs to match [orderedIds]. Entries that do not exist are ignored and the
     * remaining tabs keep their positions, so a filtered list (for example the incognito tabs of
     * the switcher) can be reordered without touching the tabs of the other mode.
     */
    fun reorderTabs(orderedIds: List<Int>) {
        if (orderedIds.isEmpty()) {
            return
        }
        val ids = orderedIds.toSet()
        val reordered = orderedIds.mapNotNull { id -> tabList.firstOrNull { it.id == id } }
        if (reordered.isEmpty()) {
            return
        }
        val slots = tabList.indices.filter { tabList[it].id in ids }
        if (slots.size != reordered.size) {
            return
        }
        slots.forEachIndexed { index, slot -> tabList[slot] = reordered[index] }
    }

    /**
     * Saves the state of the current WebViews, to a bundle which is then stored in persistent
     * storage and can be unparceled.
     */
    fun saveState() {
        val outState = Bundle(ClassLoader.getSystemClassLoader())
        logger.log(TAG, "Saving tab state")
        val previewDir = File(application.filesDir, PREVIEW_DIRECTORY)
        tabList
            .filter { !it.isIncognito && it.url.isNotBlank() && it.url != "about:blank" }
            .withIndex()
            .forEach { (index, tab) ->
                val state = if (!tab.url.isSpecialUrl()) {
                    tab.saveState()
                } else {
                    Bundle().apply { putString(URL_KEY, tab.url) }
                }
                state.putLong(KEY_LAST_ACCESS, tab.lastAccessTime)
                tab.groupId?.let { groupId ->
                    state.putString(KEY_GROUP_ID, groupId)
                    state.putString(KEY_GROUP_TITLE, tab.groupTitle)
                    state.putInt(KEY_GROUP_COLOR, tab.groupColorIndex)
                }
                val bitmap = tab.thumbnail
                if (bitmap != null && !bitmap.isRecycled) {
                    val file = File(previewDir, "preview_$index.jpg")
                    state.putString(KEY_PREVIEW, file.absolutePath)
                    val key = "${tab.id}:$index"
                    if (savedPreviewVersions[key] != tab.thumbnailVersion) {
                        savedPreviewVersions[key] = tab.thumbnailVersion
                        // Writing on the main thread would make every address change stutter.
                        diskScheduler.scheduleDirect { savePreview(bitmap, file) }
                    }
                }
                outState.putBundle(BUNDLE_KEY + index, state)
            }
        FileUtils.writeBundleToStorage(application, outState, BUNDLE_STORAGE)
            .subscribeOn(diskScheduler)
            .subscribe()
    }

    /**
     * Stores a tab card preview so restored tabs can show their last page immediately instead of
     * an empty placeholder.
     */
    private fun savePreview(bitmap: Bitmap, file: File) {
        try {
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, stream)
            }
        } catch (e: Exception) {
            file.delete()
        }
    }

    /**
     * Restores the metadata that is not part of the Gecko session: the last access time used by the
     * inactive-tab suggestion and the preview bitmap.
     */
    private class RestoredTabInitializer(
        private val delegate: TabInitializer,
        private val bundle: Bundle
    ) : TabInitializer {

        override fun initialize(session: org.mozilla.geckoview.GeckoSession, headers: Map<String, String>) {
            delegate.initialize(session, headers)
        }

        fun applyTo(tab: AbsoluteView) {
            val lastAccess = bundle.getLong(KEY_LAST_ACCESS, 0L)
            if (lastAccess > 0L) {
                tab.lastAccessTime = lastAccess
            }
            bundle.getString(KEY_GROUP_ID)?.let { groupId ->
                tab.groupId = groupId
                tab.groupTitle = bundle.getString(KEY_GROUP_TITLE)
                tab.groupColorIndex = bundle.getInt(KEY_GROUP_COLOR, 0)
            }
            bundle.getString(KEY_PREVIEW)?.let { path ->
                BitmapFactory.decodeFile(path)?.let { tab.thumbnail = it }
            }
        }
    }

    /**
     * Use this method to clear the saved state if you do not wish it to be restored when the
     * browser next starts.
     */
    fun clearSavedState() = FileUtils.deleteBundleInStorage(application, BUNDLE_STORAGE)

    /**
     * Creates an [Observable] that emits the [Bundle] state stored for each previously opened tab
     * on disk. After the list of bundle [Bundle] is read off disk, the old state will be deleted.
     * Can potentially be empty.
     */
    private fun readSavedStateFromDisk(): Observable<Bundle> = Maybe
        .fromCallable { FileUtils.readBundleFromStorage(application, BUNDLE_STORAGE) }
        .flattenAsObservable { bundle ->
            bundle.keySet()
                .filter { it.startsWith(BUNDLE_KEY) }
                .mapNotNull(bundle::getBundle)
        }
        .doOnNext { logger.log(TAG, "Restoring previous WebView state now") }

    /**
     * Returns the index of the current tab.
     *
     * @return Return the index of the current tab, or -1 if the current tab is null.
     */
    fun indexOfCurrentTab(): Int = tabList.indexOf(currentTab)

    /**
     * Returns the index of the tab.
     *
     * @return Return the index of the tab, or -1 if the tab isn't in the list.
     */
    fun indexOfTab(tab: AbsoluteView): Int = tabList.indexOf(tab)

    /**
     * Returns the [AbsoluteView] with the provided hash, or null if there is no tab with the hash.
     *
     * @param hashCode the hashcode.
     * @return the tab with an identical hash, or null.
     */
    fun getTabForHashCode(hashCode: Int): AbsoluteView? =
        tabList.firstOrNull { lightningView -> lightningView.geckoView?.let { it.hashCode() == hashCode } == true }

    /**
     * Switch the current tab to the one at the given position. It returns the selected tab that has
     * been switched to.
     *
     * @return the selected tab or null if position is out of tabs range.
     */
    fun switchToTab(position: Int): AbsoluteView? {
        logger.log(TAG, "switch to tab: $position")
        return if (position < 0 || position >= tabList.size) {
            logger.log(TAG, "Returning a null LightningView requested for position: $position")
            null
        } else {
            tabList[position].also {
                currentTab = it
                if(it.favicon == null && it.sslCertificate == null && !it.url.contains(":///") && !userPreferences.allTabs){
                    it.reload()
                }
            }
        }
    }

    companion object {

        private const val TAG = "TabsManager"

        private const val BUNDLE_KEY = "WEBVIEW_"
        private const val URL_KEY = "URL_KEY"
        private const val KEY_LAST_ACCESS = "TAB_LAST_ACCESS"
        private const val KEY_PREVIEW = "TAB_PREVIEW"
        private const val KEY_GROUP_ID = "TAB_GROUP_ID"
        private const val KEY_GROUP_TITLE = "TAB_GROUP_TITLE"
        private const val KEY_GROUP_COLOR = "TAB_GROUP_COLOR"
        private const val PREVIEW_DIRECTORY = "tab_previews"
        private const val BUNDLE_STORAGE = "SAVED_TABS.parcel"

        /** Number of colors in the tab group accent palette. */
        const val TAB_GROUP_COLORS = 6
    }

}
