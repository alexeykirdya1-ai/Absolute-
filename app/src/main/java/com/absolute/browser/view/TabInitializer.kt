package com.absolute.browser.view

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import androidx.appcompat.app.AlertDialog
import com.absolute.browser.R
import com.absolute.browser.constant.SCHEME_BOOKMARKS
import com.absolute.browser.constant.SCHEME_HOMEPAGE
import com.absolute.browser.di.DiskScheduler
import com.absolute.browser.di.MainScheduler
import com.absolute.browser.extensions.resizeAndShow
import com.absolute.browser.html.HtmlPageFactory
import com.absolute.browser.html.bookmark.BookmarkPageFactory
import com.absolute.browser.html.download.DownloadPageFactory
import com.absolute.browser.html.history.HistoryPageFactory
import com.absolute.browser.html.homepage.HomePageFactory
import com.absolute.browser.html.incognito.IncognitoPageFactory
import com.absolute.browser.preference.UserPreferences
import dagger.Reusable
import io.reactivex.Scheduler
import io.reactivex.rxkotlin.subscribeBy
import org.mozilla.geckoview.GeckoSession
import javax.inject.Inject

/**
 * An initializer that is run on a [AbsoluteView] after it is created.
 */
interface TabInitializer {

    /**
     * Initialize the [GeckoSession] instance held by the [AbsoluteView]. If a url is loaded,
     * the provided [headers] should be used to load the url.
     */
    fun initialize(session: GeckoSession, headers: Map<String, String>)

}

/**
 * Loads a url in a [GeckoSession] honoring the additional request headers.
 *
 * The load is posted to the main looper because GeckoView attaches its own initial `about:blank`
 * page asynchronously after [org.mozilla.geckoview.GeckoView.setSession]; loading immediately would
 * let that blank page win over the url the tab was created with.
 */
internal fun GeckoSession.loadUrlWithHeaders(url: String, headers: Map<String, String>) {
    Handler(Looper.getMainLooper()).postDelayed({
        val loader = GeckoSession.Loader().uri(url)
        if (headers.isNotEmpty()) {
            loader.additionalHeaders(headers)
        }
        try {
            load(loader)
        } catch (ignored: IllegalStateException) {
            // The session was closed before the initial load could start.
        }
    }, INITIAL_LOAD_DELAY_MS)
}

private const val INITIAL_LOAD_DELAY_MS = 300L

/**
 * An initializer that loads a [url].
 */
class UrlInitializer(private val url: String) : TabInitializer {

    override fun initialize(session: GeckoSession, headers: Map<String, String>) {
        session.loadUrlWithHeaders(url, headers)
    }

}

/**
 * An initializer that displays the page set as the user's homepage preference.
 */
@Reusable
class HomePageInitializer @Inject constructor(
    private val userPreferences: UserPreferences,
    private val startPageInitializer: StartPageInitializer,
    private val bookmarkPageInitializer: BookmarkPageInitializer
) : TabInitializer {

    override fun initialize(session: GeckoSession, headers: Map<String, String>) {
        val homepage = userPreferences.homepage

        when (homepage) {
            SCHEME_HOMEPAGE -> startPageInitializer
            SCHEME_BOOKMARKS -> bookmarkPageInitializer
            else -> UrlInitializer(homepage)
        }.initialize(session, headers)
    }

}

/**
 * An initializer that displays the page set as the user's incognito homepage preference.
 */
@Reusable
class IncognitoPageInitializer @Inject constructor(
        private val userPreferences: UserPreferences,
        private val startIncognitoPageInitializer: StartIncognitoPageInitializer,
        private val bookmarkPageInitializer: BookmarkPageInitializer
) : TabInitializer {

    override fun initialize(session: GeckoSession, headers: Map<String, String>) {
        val homepage = userPreferences.homepage

        when (homepage) {
            SCHEME_HOMEPAGE -> startIncognitoPageInitializer
            SCHEME_BOOKMARKS -> bookmarkPageInitializer
            else -> UrlInitializer(homepage)
        }.initialize(session, headers)
    }

}

/**
 * An initializer that displays the start page.
 */
@Reusable
class StartPageInitializer @Inject constructor(
    homePageFactory: HomePageFactory,
    @DiskScheduler diskScheduler: Scheduler,
    @MainScheduler foregroundScheduler: Scheduler
) : HtmlPageFactoryInitializer(homePageFactory, diskScheduler, foregroundScheduler)

/**
 * An initializer that displays the start incognito page.
 */
@Reusable
class StartIncognitoPageInitializer @Inject constructor(
        incognitoPageFactory: IncognitoPageFactory,
        @DiskScheduler diskScheduler: Scheduler,
        @MainScheduler foregroundScheduler: Scheduler
) : HtmlPageFactoryInitializer(incognitoPageFactory, diskScheduler, foregroundScheduler)

/**
 * An initializer that displays the bookmark page.
 */
@Reusable
class BookmarkPageInitializer @Inject constructor(
    bookmarkPageFactory: BookmarkPageFactory,
    @DiskScheduler diskScheduler: Scheduler,
    @MainScheduler foregroundScheduler: Scheduler
) : HtmlPageFactoryInitializer(bookmarkPageFactory, diskScheduler, foregroundScheduler)

/**
 * An initializer that displays the download page.
 */
@Reusable
class DownloadPageInitializer @Inject constructor(
    downloadPageFactory: DownloadPageFactory,
    @DiskScheduler diskScheduler: Scheduler,
    @MainScheduler foregroundScheduler: Scheduler
) : HtmlPageFactoryInitializer(downloadPageFactory, diskScheduler, foregroundScheduler)

/**
 * An initializer that displays the history page.
 */
@Reusable
class HistoryPageInitializer @Inject constructor(
    historyPageFactory: HistoryPageFactory,
    @DiskScheduler diskScheduler: Scheduler,
    @MainScheduler foregroundScheduler: Scheduler
) : HtmlPageFactoryInitializer(historyPageFactory, diskScheduler, foregroundScheduler)

/**
 * An initializer that loads the url built by the [HtmlPageFactory].
 */
abstract class HtmlPageFactoryInitializer(
    private val htmlPageFactory: HtmlPageFactory,
    @DiskScheduler private val diskScheduler: Scheduler,
    @MainScheduler private val foregroundScheduler: Scheduler
) : TabInitializer {

    override fun initialize(session: GeckoSession, headers: Map<String, String>) {
        htmlPageFactory
            .buildPage()
            .subscribeOn(diskScheduler)
            .observeOn(foregroundScheduler)
            .subscribeBy(
                onSuccess = { session.loadUrlWithHeaders(it, headers) },
                // A broken start page must not take the whole browser down; the session is left
                // on the blank page instead.
                onError = { }
            )
    }

}

/**
 * An initializer used for `target="_blank"` links.
 *
 * GeckoView handles new windows through [GeckoSession.NavigationDelegate.onNewSession] and the
 * browser UI opens a dedicated tab, so nothing has to be transferred here.
 */
class ResultMessageInitializer(private val resultMessage: Message) : TabInitializer {

    override fun initialize(session: GeckoSession, headers: Map<String, String>) = Unit

}

/**
 * An initializer that restores the session state using the [bundle].
 */
class BundleInitializer(private val bundle: Bundle) : TabInitializer {

    override fun initialize(session: GeckoSession, headers: Map<String, String>) {
        val state = bundle.getString(AbsoluteView.KEY_SESSION_STATE)
        if (state != null) {
            try {
                val sessionState = GeckoSession.SessionState.fromString(state)
                if (sessionState != null) {
                    Handler(Looper.getMainLooper()).postDelayed({
                        try {
                            session.restoreState(sessionState)
                        } catch (ignored: IllegalStateException) {
                            // The session was closed before the state could be restored.
                        }
                    }, INITIAL_LOAD_DELAY_MS)
                    return
                }
            } catch (e: Exception) {
                // The state could not be restored, fall back to the last url.
            }
        }
        bundle.getString(AbsoluteView.KEY_URL)?.let { url ->
            if (url.isNotBlank() && url != "about:blank") {
                session.loadUrlWithHeaders(url, headers)
            }
        }
    }

}

/**
 * An initializer that does not load anything into the session.
 */
class NoOpInitializer : TabInitializer {

    override fun initialize(session: GeckoSession, headers: Map<String, String>) = Unit

}

/**
 * Ask the user's permission before loading the [url] and load the homepage instead if they deny
 * permission.
 */
class PermissionInitializer(
    private val url: String,
    private val activity: Activity,
    private val homePageInitializer: HomePageInitializer
) : TabInitializer {

    override fun initialize(session: GeckoSession, headers: Map<String, String>) {
        AlertDialog.Builder(activity).apply {
            setTitle(R.string.title_warning)
            setMessage(R.string.message_blocked_local)
            setCancelable(false)
            setOnDismissListener {
                homePageInitializer.initialize(session, headers)
            }
            setNegativeButton(android.R.string.cancel, null)
            setPositiveButton(R.string.action_open) { _, _ ->
                UrlInitializer(url).initialize(session, headers)
            }
        }.resizeAndShow()
    }

}
