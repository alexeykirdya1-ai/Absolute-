package com.absolute.browser.search.engine

import com.absolute.browser.R

/**
 * The Searx search engine.
 *
 */
class SearxSearch : BaseSearchEngine(
    "resource://android/assets/searx.webp",
    "https://www.searx.be/?q=",
    R.string.search_engine_searx
)
