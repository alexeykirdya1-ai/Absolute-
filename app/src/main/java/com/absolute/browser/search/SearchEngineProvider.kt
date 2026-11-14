package com.absolute.browser.search

import android.app.Application
import com.absolute.browser.di.SuggestionsClient
import com.absolute.browser.log.Logger
import com.absolute.browser.preference.UserPreferences
import com.absolute.browser.search.engine.*
import com.absolute.browser.search.suggestions.*
import dagger.Reusable
import io.reactivex.Single
import okhttp3.OkHttpClient
import javax.inject.Inject

/**
 * The model that provides the search engine based
 * on the user's preference.
 */
@Reusable
class  SearchEngineProvider @Inject constructor(
    private val userPreferences: UserPreferences,
    @SuggestionsClient private val okHttpClient: Single<OkHttpClient>,
    private val requestFactory: RequestFactory,
    private val application: Application,
    private val logger: Logger
) {

    /**
     * Provide the [SuggestionsRepository] that maps to the user's current preference.
     */
    fun provideSearchSuggestions(): SuggestionsRepository =
        when (userPreferences.searchSuggestionChoice) {
            0 -> GoogleSuggestionsModel(okHttpClient, requestFactory, application, logger)
            1 -> DuckSuggestionsModel(okHttpClient, requestFactory, application, logger)
            2 -> BaiduSuggestionsModel(okHttpClient, requestFactory, application, logger)
            3 -> NaverSuggestionsModel(okHttpClient, requestFactory, application, logger)
            4 -> NoOpSuggestionsRepository()
            else -> GoogleSuggestionsModel(okHttpClient, requestFactory, application, logger)
        }

    /**
     * Provide the [BaseSearchEngine] that maps to the user's current preference.
     *
     * Only Custom, Google, Yandex, Bing and DuckDuckGo are offered now. Older saved preference
     * values are mapped onto this shorter list instead of being dropped.
     */
    fun provideSearchEngine(): BaseSearchEngine =
        provideAllSearchEngines()[normalizedSearchChoice()]

    /**
     * Returns the index of the current search engine inside [provideAllSearchEngines].
     *
     * Preferences saved by older versions may point at an engine that no longer exists, so the
     * stored value is translated to the closest remaining engine first.
     */
    fun normalizedSearchChoice(): Int = when (userPreferences.searchChoice) {
        0 -> 0 // Custom
        10 -> 2 // Yandex used to be index 10
        3 -> 3 // Bing
        7, 8 -> 4 // DuckDuckGo / DuckDuckGo Lite
        else -> 1 // Google, including legacy Ask/Yahoo/StartPage/Baidu/Naver/Ecosia/Ekoru/Searx
    }

    /**
     * Return the serializable index of of the provided [BaseSearchEngine].
     *
     * The legacy index of each engine is kept, so preferences written by older versions keep
     * pointing at the same engine after the list was shortened.
     */
    fun mapSearchEngineToPreferenceIndex(searchEngine: BaseSearchEngine): Int =
        when (searchEngine) {
            is CustomSearch -> 0
            is GoogleSearch -> 1
            is BingSearch -> 3
            is DuckSearch -> 7
            is YandexSearch -> 10
            else -> 1
        }

    /**
     * Provide a list of all supported search engines.
     */
    fun provideAllSearchEngines(): List<BaseSearchEngine> = listOf(
        CustomSearch(userPreferences.searchUrl),
        GoogleSearch(),
        YandexSearch(),
        BingSearch(),
        DuckSearch()
    )

}
