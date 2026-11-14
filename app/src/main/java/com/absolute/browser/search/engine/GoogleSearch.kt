package com.absolute.browser.search.engine

import com.absolute.browser.R

/**
 * The Google search engine.
 *
 * See https://www.google.com/images/srpr/logo11w.png for the icon.
 */
class GoogleSearch : BaseSearchEngine(
    "resource://android/assets/google.webp",
    "https://www.google.com/search?client=absolute&ie=UTF-8&oe=UTF-8&q=",
    R.string.search_engine_google
)
