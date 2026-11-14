package com.absolute.browser.search.engine

import com.absolute.browser.R

/**
 * A custom search engine.
 */
class CustomSearch(queryUrl: String) : BaseSearchEngine(
    "resource://android/assets/absolute_search.svg",
    queryUrl,
    R.string.search_engine_custom
)
