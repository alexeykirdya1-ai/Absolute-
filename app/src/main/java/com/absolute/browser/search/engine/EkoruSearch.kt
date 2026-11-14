package com.absolute.browser.search.engine

import com.absolute.browser.R

/**
 * The Baidu search engine.
 *
 * See http://www.baidu.com/img/bdlogo.gif for the icon.
 */
class EkoruSearch : BaseSearchEngine(
    "resource://android/assets/ekoru.webp",
    "https://www.ekoru.org/?ext=absolute&q=",
    R.string.ekoru
)
