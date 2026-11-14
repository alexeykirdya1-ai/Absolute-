package com.absolute.browser.search.engine

import com.absolute.browser.R

/**
 * The Baidu search engine.
 *
 * See http://www.baidu.com/img/bdlogo.gif for the icon.
 */
class BaiduSearch : BaseSearchEngine(
    "resource://android/assets/baidu.webp",
    "https://www.baidu.com/s?wd=",
    R.string.search_engine_baidu
)
