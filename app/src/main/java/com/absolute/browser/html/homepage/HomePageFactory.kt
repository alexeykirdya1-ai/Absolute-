package com.absolute.browser.html.homepage

import android.app.Application
import android.content.res.Resources
import com.absolute.browser.AppTheme
import com.absolute.browser.R
import com.absolute.browser.constant.FILE
import com.absolute.browser.html.HtmlPageFactory
import com.absolute.browser.html.assetIconDataUri
import com.absolute.browser.preference.UserPreferences
import com.absolute.browser.search.SearchEngineProvider
import com.absolute.browser.search.engine.BingSearch
import com.absolute.browser.search.engine.CustomSearch
import com.absolute.browser.search.engine.DuckSearch
import com.absolute.browser.search.engine.GoogleSearch
import com.absolute.browser.search.engine.YandexSearch
import dagger.Reusable
import io.reactivex.Single
import java.io.File
import java.io.FileWriter
import javax.inject.Inject


/**
 * A factory for the home page.
 */
@Reusable
class HomePageFactory @Inject constructor(
        private val application: Application,
        private val searchEngineProvider: SearchEngineProvider,
        private val homePageReader: HomePageReader,
        private var userPreferences: UserPreferences,
        private var resources: Resources
) : HtmlPageFactory {

    private val title = application.getString(R.string.home)

    override fun buildPage(): Single<String> = Single
        .just(searchEngineProvider.provideSearchEngine())
        .map { searchEngine ->
            val engine = when (searchEngine) {
                is GoogleSearch -> Engine.GOOGLE
                is YandexSearch -> Engine.YANDEX
                is BingSearch -> Engine.BING
                is DuckSearch -> Engine.DUCK
                is CustomSearch -> Engine.CUSTOM
                else -> Engine.GOOGLE
            }

            copyAbsoluteSpace()

            val icon = application.assetIconDataUri(searchEngine.iconUrl)
            val content = homePageReader.provideHtml(application)
                .replace("<html lang=\"ru\">", "<html lang=\"ru\" class=\"theme-${themeName()} engine-${engine.id}\">")
                .replace("\${TITLE}", title)
                .replace("\${ENGINE}", engine.id)
                .replace("\${THEME}", themeName())
                .replace("\${BRAND}", engine.brand(resources))
                .replace("\${TAGLINE}", resources.getString(R.string.homepage_tagline))
                .replace("\${PLACEHOLDER}", resources.getString(engine.placeholderRes))
                .replace("\${SUBMIT_LABEL}", resources.getString(engine.submitRes))
                .replace("\${LOGO}", icon)
                .replace("\${BASE_URL}", jsString(searchEngine.queryUrl))
                .replace("\${ENDPOINT}", jsString(userPreferences.newsEndpoint))
                .replace("\${DEFAULT_SHORTCUT_URL}", jsString(absoluteSpaceFile().toURI().toString()))
                .replace("\${SHORTCUTS_ENABLED}", userPreferences.showShortcuts.toString())

            Pair(createHomePage(), content)
        }
        .doOnSuccess { (page, content) ->
            FileWriter(page, false).use { it.write(content) }
        }
        .map { (page, _) -> "$FILE$page" }

    /** Copies the built-in A-SPACE page next to the home page, so it can be opened as a shortcut. */
    private fun copyAbsoluteSpace() {
        try {
            application.assets.open(ABSOLUTE_SPACE_ASSET).use { input ->
                absoluteSpaceFile().outputStream().use { output -> input.copyTo(output) }
            }
        } catch (e: Exception) {
            // The shortcut falls back to opening a missing file; nothing else depends on it.
        }
    }

    private fun absoluteSpaceFile() = File(application.filesDir, ABSOLUTE_SPACE_FILENAME)

    private fun themeName(): String = when {
        userPreferences.startPageThemeEnabled && userPreferences.useTheme == AppTheme.BLACK -> "black"
        userPreferences.startPageThemeEnabled && userPreferences.useTheme == AppTheme.DARK -> "dark"
        else -> "light"
    }

    /**
     * Create the home page file.
     */
    fun createHomePage() = File(application.filesDir, FILENAME)

    /** Escapes a value so it can be embedded inside a double-quoted JavaScript string. */
    private fun jsString(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "")

    private enum class Engine(
        val id: String,
        val placeholderRes: Int,
        val submitRes: Int
    ) {
        GOOGLE("google", R.string.homepage_search_google, R.string.homepage_submit_search) {
            override fun brand(resources: Resources): String =
                "<span class=\"g1\">G</span><span class=\"g2\">o</span><span class=\"g3\">o</span>" +
                    "<span class=\"g4\">g</span><span class=\"g5\">l</span><span class=\"g6\">e</span>"
        },
        YANDEX("yandex", R.string.homepage_search_yandex, R.string.homepage_submit_find) {
            override fun brand(resources: Resources): String = "Яндекс"
        },
        BING("bing", R.string.homepage_search_bing, R.string.homepage_submit_search) {
            override fun brand(resources: Resources): String = "Bing"
        },
        DUCK("duckduckgo", R.string.homepage_search_duckduckgo, R.string.homepage_submit_search) {
            override fun brand(resources: Resources): String =
                "<span class=\"duck-red\">Duck</span>DuckGo"
        },
        CUSTOM("custom", R.string.homepage_search_custom, R.string.homepage_submit_search) {
            override fun brand(resources: Resources): String = "Absolute"
        };

        abstract fun brand(resources: Resources): String
    }

    companion object {

        const val FILENAME = "homepage.html"
        const val ABSOLUTE_SPACE_FILENAME = "absolute-space.html"
        private const val ABSOLUTE_SPACE_ASSET = "absolute-space.html"

    }

}
