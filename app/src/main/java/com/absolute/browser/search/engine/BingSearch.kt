package com.absolute.browser.search.engine

import com.absolute.browser.R

/**
 * The Bing search engine.
 *
 * See http://upload.wikimedia.org/wikipedia/commons/thumb/b/b1/Bing_logo_%282013%29.svg/500px-Bing_logo_%282013%29.svg.png
 * for the icon.
 */
class BingSearch : BaseSearchEngine(
    "resource://android/assets/bing.webp",
    "https://www.bing.com/search?q=",
    R.string.search_engine_bing
)
