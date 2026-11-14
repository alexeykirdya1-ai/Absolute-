package com.absolute.browser.search.engine

import com.absolute.browser.R

/**
 * The Ask search engine.
 */
class AskSearch : BaseSearchEngine(
    "resource://android/assets/ask.webp",
    "http://www.ask.com/web?qsrc=0&o=0&l=dir&qo=Absolute&q=",
    R.string.search_engine_ask
)
