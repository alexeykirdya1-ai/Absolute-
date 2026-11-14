package com.absolute.browser.search.engine

import com.absolute.browser.R

/**
 * The StartPage search engine.
 */
class StartPageSearch : BaseSearchEngine(
    "resource://android/assets/startpage.webp",
    "https://startpage.com/do/search?language=english&query=",
    R.string.search_engine_startpage
)
