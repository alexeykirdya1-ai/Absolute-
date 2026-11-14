package com.absolute.browser.browser.tabs

import com.absolute.browser.view.AbsoluteView
import com.absolute.browser.utils.isStartPageUrl
import android.graphics.Bitmap

/**
 * @param id The unique id of the tab.
 * @param title The title of the tab.
 * @param favicon The favicon of the tab, may be null.
 * @param thumbnail The thumbnail preview bitmap of the tab page.
 * @param url The url of the tab.
 * @param lastAccessTime The last time this tab was accessed/used.
 * @param isForegroundTab True if the tab is in the foreground, false otherwise.
 * @param isStartPage True when the tab shows the browser start page.
 */
data class TabViewState(
    val id: Int,
    val title: String,
    val favicon: Bitmap?,
    val thumbnail: Bitmap?,
    val url: String,
    val lastAccessTime: Long,
    val isForegroundTab: Boolean,
    val isStartPage: Boolean
)

/**
 * Converts a [AbsoluteView] to a [TabViewState].
 */
fun AbsoluteView.asTabViewState() = TabViewState(
    id = id,
    title = title,
    favicon = favicon,
    thumbnail = captureThumbnail(),
    url = url,
    lastAccessTime = lastAccessTime,
    isForegroundTab = isForegroundTab,
    isStartPage = url.isStartPageUrl()
)
