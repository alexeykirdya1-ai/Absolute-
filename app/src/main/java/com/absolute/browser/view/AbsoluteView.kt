/*
 * Copyright 2014 A.C.R. Development
 */

package com.absolute.browser.view

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.*
import android.net.http.SslCertificate
import android.os.Bundle
import android.os.Handler
import android.os.Message
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintJob
import android.print.PrintManager
import android.view.*
import android.view.GestureDetector.SimpleOnGestureListener
import android.view.View.OnTouchListener
import android.widget.Toast
import androidx.collection.ArrayMap
import com.absolute.browser.constant.DESKTOP_USER_AGENT
import com.absolute.browser.controller.UIController
import com.absolute.browser.di.DatabaseScheduler
import com.absolute.browser.di.MainScheduler
import com.absolute.browser.di.injector
import com.absolute.browser.dialog.LightningDialogBuilder
import com.absolute.browser.isSupported
import com.absolute.browser.log.Logger
import com.absolute.browser.network.NetworkConnectivityModel
import com.absolute.browser.preference.UserPreferences
import com.absolute.browser.preference.userAgent
import com.absolute.browser.ssl.SslState
import com.absolute.browser.utils.*
import com.absolute.browser.view.find.FindResults
import io.reactivex.Observable
import io.reactivex.Scheduler
import io.reactivex.disposables.Disposable
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.GeckoViewPrintDocumentAdapter
import java.io.InputStream
import java.lang.ref.WeakReference
import java.security.cert.X509Certificate
import javax.inject.Inject

/**
 * [AbsoluteView] acts as a tab for the browser, handling the [GeckoSession] creation and
 * handling logic, as well as properly initialing it. All interactions with the rendering engine
 * should be made through this class.
 */
class AbsoluteView(
        private val activity: Activity,
        tabInitializer: TabInitializer,
        val isIncognito: Boolean,
        private val homePageInitializer: HomePageInitializer,
        private val incognitoPageInitializer: IncognitoPageInitializer,
        private val bookmarkPageInitializer: BookmarkPageInitializer,
        private val downloadPageInitializer: DownloadPageInitializer,
        private val historyPageInitializer: HistoryPageInitializer,
        private val logger: Logger
) {

    /**
     * The unique ID of the view.
     */
    val id = View.generateViewId()

    /**
     * Getter for the [AbsoluteViewTitle] of the current tab.
     */
    val titleInfo: AbsoluteViewTitle

    /**
     * Gets the current [GeckoView] instance of the tab.
     */
    var geckoView: GeckoView? = null
        private set

    /**
     * Gets the current [GeckoSession] instance of the tab.
     */
    var session: GeckoSession? = null
        private set

    private val uiController: UIController
    private val gestureDetector: GestureDetector
    private val paint = Paint()

    /**
     * Sets whether this tab was the result of a new intent sent to the browser.
     */
    var isNewTab: Boolean = false

    /**
     * Last access timestamp for inactive tabs detection.
     */
    var lastAccessTime: Long = System.currentTimeMillis()

    /**
     * Identifier of the tab group this tab belongs to, or null when the tab is standalone.
     */
    var groupId: String? = null

    /**
     * Title of the group. It is stored on every member tab so that groups survive a restart
     * without a separate database.
     */
    var groupTitle: String? = null

    /** Palette index used to paint the group accent. */
    var groupColorIndex: Int = 0

    /**
     * This method sets the tab as the foreground tab or the background tab.
     */
    var isForegroundTab: Boolean = false
        set(isForeground) {
            if (field && !isForeground) {
                captureThumbnail()
            }
            if (isForeground) {
                lastAccessTime = System.currentTimeMillis()
                // Refresh the preview after the tab has been attached and drawn again.
                requestThumbnailCaptureDelayed()
            }
            field = isForeground
            uiController.tabChanged(this)
        }

    /**
     * Gets whether or not the page rendering is inverted or not. The main purpose of this is to
     * indicate that JavaScript should be run at the end of a page load to invert only the images
     * back to their non-inverted states.
     */
    var invertPage = false
        private set
    var toggleDesktop = false

    /**
     * This method gets the additional headers that should be added with each request the browser
     * makes.
     */
    internal val requestHeaders = ArrayMap<String, String>()

    private val maxFling: Float

    @Inject internal lateinit var userPreferences: UserPreferences
    @Inject internal lateinit var dialogBuilder: LightningDialogBuilder
    @Inject internal lateinit var proxyUtils: ProxyUtils
    @Inject @field:DatabaseScheduler internal lateinit var databaseScheduler: Scheduler
    @Inject @field:MainScheduler internal lateinit var mainScheduler: Scheduler
    @Inject lateinit var networkConnectivityModel: NetworkConnectivityModel

    private val AbsoluteWebClient: AbsoluteWebClient
    private val AbsoluteChromeClient: AbsoluteChromeClient

    private val networkDisposable: Disposable

    /**
     * This method determines whether the current tab is visible or not.
     */
    val isShown: Boolean
        get() = geckoView?.isShown == true

    /**
     * Gets the current progress of the page.
     */
    val progress: Int
        get() = AbsoluteWebClient.currentProgress

    /**
     * Get the current user agent used by the engine.
     */
    private val userAgent: String
        get() = session?.settings?.userAgentOverride ?: ""

    /**
     * Gets the favicon currently in use by the page.
     */
    val favicon: Bitmap?
        get() = titleInfo.getFavicon()

    /**
     * Holds cached thumbnail bitmap for tab card preview.
     */
    var thumbnail: Bitmap? = null

    /** Incremented every time [thumbnail] changes; used to avoid rewriting unchanged previews. */
    var thumbnailVersion: Long = 0L
        private set

    private var thumbnailRequestInFlight = false
    private var thumbnailRequestPending = false

    /**
     * Returns the cached preview for this tab, requesting a fresh capture from GeckoView when the
     * tab is in the foreground and no preview has been captured yet.
     */
    fun captureThumbnail(): Bitmap? {
        if (thumbnail == null && isForegroundTab) {
            requestThumbnailCapture()
        }
        return thumbnail
    }

    /**
     * Schedules a preview capture after the current frame has been rendered.
     *
     * A capture requested immediately after a page load often returns the previous frame or an
     * empty surface, which made previews appear only from time to time.
     */
    fun requestThumbnailCaptureDelayed(delayMs: Long = 450L) {
        val view = geckoView ?: return
        view.postDelayed({ requestThumbnailCapture() }, delayMs)
    }

    /**
     * Asks GeckoView for the composited pixels of this tab. This is the only reliable way to grab
     * a preview; drawing the [GeckoView] into a [Canvas] yields a blank bitmap because the page is
     * rendered into a separate surface.
     */
    fun requestThumbnailCapture() {
        val view = geckoView ?: return
        if (view.width <= 0 || view.height <= 0) return
        // A request that arrives while another capture is running must not be lost: the page may
        // have changed in the meantime. Remember it and run it after the current one finishes.
        if (thumbnailRequestInFlight) {
            thumbnailRequestPending = true
            return
        }
        thumbnailRequestInFlight = true
        try {
            view.capturePixels().accept({ bitmap ->
                thumbnailRequestInFlight = false
                if (bitmap != null) {
                    thumbnail = scaleThumbnail(bitmap)
                    thumbnailVersion++
                    uiController.tabChanged(this)
                }
                runPendingThumbnailCapture()
            }, {
                thumbnailRequestInFlight = false
                runPendingThumbnailCapture()
            })
        } catch (e: Exception) {
            thumbnailRequestInFlight = false
            runPendingThumbnailCapture()
        }
    }

    private fun runPendingThumbnailCapture() {
        if (thumbnailRequestPending) {
            thumbnailRequestPending = false
            requestThumbnailCapture()
        }
    }

    private fun scaleThumbnail(bitmap: Bitmap): Bitmap {
        val maxWidth = 480
        if (bitmap.width <= maxWidth) return bitmap
        val height = (bitmap.height * (maxWidth.toFloat() / bitmap.width)).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, maxWidth, height, true)
    }

    /**
     * Get the current title of the page, retrieved from the title object.
     */
    val title: String
        get() = titleInfo.getTitle() ?: ""

    /**
     * GeckoView does not expose an [SslCertificate] the same way the platform WebView does,
     * the certificate is available through [currentSslState].
     */
    val sslCertificate: SslCertificate?
        get() = null

    /**
     * The X.509 certificate of the current page as reported by GeckoView, or `null` when the
     * certificate belongs to another origin than the page currently displayed.
     */
    val certificate: X509Certificate?
        get() = if (AbsoluteWebClient.hasSecurityStateFor(url)) AbsoluteWebClient.certificate else null

    /** True when the displayed HTTPS page loaded insecure content. */
    val mixedContent: Boolean
        get() = AbsoluteWebClient.hasSecurityStateFor(url) && AbsoluteWebClient.mixedContent

    /** True when the displayed page failed because of an invalid certificate. */
    val certificateError: Boolean
        get() = AbsoluteWebClient.hasSecurityStateFor(url) && AbsoluteWebClient.certificateError

    /** True when GeckoView Safe Browsing blocked the displayed page. */
    val dangerousSite: Boolean
        get() = AbsoluteWebClient.hasSecurityStateFor(url) && AbsoluteWebClient.dangerousSite

    /**
     * Get the current URL of the tab, or an empty string.
     */
    val url: String
        get() = AbsoluteWebClient.currentUrl

    init {
        activity.injector.inject(this)
        uiController = activity as UIController

        titleInfo = AbsoluteViewTitle(activity)

        maxFling = ViewConfiguration.get(activity).scaledMaximumFlingVelocity.toFloat()
        AbsoluteWebClient = AbsoluteWebClient(activity, this)
        AbsoluteChromeClient = AbsoluteChromeClient(activity, this)
        gestureDetector = GestureDetector(activity, CustomGestureListener())

        val newSession = GeckoEngine.newSession(activity, isIncognito)
        val view = GeckoView(activity).apply {
            id = this@AbsoluteView.id
            isFocusableInTouchMode = true
            isFocusable = true
            isSaveEnabled = true
            setBackgroundColor(Color.WHITE)
            setOnTouchListener(TouchListener())
        }

        session = newSession
        geckoView = view

        AbsoluteWebClient.attach(newSession)
        AbsoluteChromeClient.attach(newSession)
        view.setSession(newSession)

        initializePreferences()

        tabInitializer.initialize(newSession, requestHeaders)

        networkDisposable = networkConnectivityModel.connectivity()
            .observeOn(mainScheduler)
            .subscribe(::setNetworkAvailable)
    }

    fun setWhitelistIntent(a: Boolean) {
        AbsoluteWebClient.setWhitelist(a)
    }

    /**
     * Returns the SSL state for [url] (the current page by default).
     *
     * A state that was reported for a different origin is discarded, so the lock can never show a
     * secure page that is no longer displayed.
     */
    fun currentSslState(url: String? = this.url): SslState =
        if (AbsoluteWebClient.hasSecurityStateFor(url)) AbsoluteWebClient.sslState else SslState.None

    fun hasSecurityStateFor(url: String? = this.url): Boolean =
        AbsoluteWebClient.hasSecurityStateFor(url)

    /** Allows HTTP for the rest of the current navigation after an HTTPS-Only fallback. */
    fun allowHttpFallbackForNavigation() =
        AbsoluteWebClient.allowHttpFallbackForNavigation()

    fun sslStateObservable(): Observable<SslState> = AbsoluteWebClient.sslStateObservable()

    /**
     * This method loads the homepage for the browser. Either it loads the URL stored as the
     * homepage, or loads the startpage or bookmark page if either of those are set as the homepage.
     */
    fun loadHomePage() {
        if (isIncognito) {
            reinitialize(incognitoPageInitializer)
        } else {
            reinitialize(homePageInitializer)
        }
    }

    private fun reinitialize(tabInitializer: TabInitializer) {
        session?.let { tabInitializer.initialize(it, requestHeaders) }
    }

    /**
     * This function loads the bookmark page via the [BookmarkPageInitializer].
     */
    fun loadBookmarkPage() {
        reinitialize(bookmarkPageInitializer)
    }

    /**
     * This function loads the download page via the [DownloadPageInitializer].
     */
    fun loadDownloadsPage() {
        reinitialize(downloadPageInitializer)
    }

    /**
     * This function loads the history page via the [HistoryPageInitializer].
     */
    fun loadHistoryPage() {
        reinitialize(historyPageInitializer)
    }

    /**
     * Initialize the preference driven settings of the session. This method must be called whenever
     * the preferences are changed within SharedPreferences.
     */
    @SuppressLint("NewApi", "SetJavaScriptEnabled")
    fun initializePreferences() {
        val geckoSession = session ?: return

        AbsoluteWebClient.updatePreferences()

        val modifiesHeaders = userPreferences.doNotTrackEnabled
            || userPreferences.saveDataEnabled
            || userPreferences.removeIdentifyingHeadersEnabled

        if (userPreferences.doNotTrackEnabled) {
            requestHeaders[HEADER_DNT] = "1"
        } else {
            requestHeaders.remove(HEADER_DNT)
        }

        if (userPreferences.saveDataEnabled) {
            requestHeaders[HEADER_SAVEDATA] = "on"
        } else {
            requestHeaders.remove(HEADER_SAVEDATA)
        }

        if (userPreferences.removeIdentifyingHeadersEnabled) {
            requestHeaders[HEADER_REQUESTED_WITH] = ""
            requestHeaders[HEADER_WAP_PROFILE] = ""
        } else {
            requestHeaders.remove(HEADER_REQUESTED_WITH)
            requestHeaders.remove(HEADER_WAP_PROFILE)
        }

        setColorMode(userPreferences.renderingMode)

        geckoSession.settings.allowJavascript = userPreferences.javaScriptEnabled
        geckoSession.settings.suspendMediaWhenInactive = true

        setUserAgentForPreference(userPreferences)

        try {
            GeckoEngine.runtime(activity).settings.setPreferredColorScheme(
                    if (userPreferences.darkModeExtension) {
                        GeckoRuntimeSettings.COLOR_SCHEME_DARK
                    } else {
                        GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
                    }
            )
        } catch (e: Exception) {
            logger.log(TAG, "Unable to change the preferred color scheme", e)
        }
    }

    /**
     * This method is used to toggle the user agent between desktop and the current preference of
     * the user.
     */
    fun toggleDesktopUA() {
        toggleDesktop = !toggleDesktop
        session?.let {
            it.settings.userAgentMode = if (toggleDesktop) {
                GeckoSessionSettingsConstants.USER_AGENT_MODE_DESKTOP
            } else {
                GeckoSessionSettingsConstants.USER_AGENT_MODE_MOBILE
            }
        }
    }

    /**
     * This method sets the user agent of the current tab based on the user's preference
     */
    private fun setUserAgentForPreference(userPreferences: UserPreferences) {
        val session = session ?: return
        session.settings.userAgentMode = if (toggleDesktop) {
            GeckoSessionSettingsConstants.USER_AGENT_MODE_DESKTOP
        } else {
            GeckoSessionSettingsConstants.USER_AGENT_MODE_MOBILE
        }
        if (!toggleDesktop) {
            session.settings.userAgentOverride = userPreferences.userAgent()
        } else {
            session.settings.userAgentOverride = DESKTOP_USER_AGENT
        }
    }

    /**
     * Save the state of the tab and return it as a [Bundle].
     */
    fun saveState(): Bundle = Bundle().apply {
        if (url.isNotBlank() && url != "about:blank") {
            putString(KEY_URL, url)
            AbsoluteWebClient.sessionState?.let {
                putString(KEY_SESSION_STATE, it.toString())
            }
        }
    }

    /**
     * Pause the current session.
     */
    fun onPause() {
        session?.setActive(false)
        logger.log(TAG, "Session onPause")
    }

    /**
     * Resume the current session.
     */
    fun onResume() {
        session?.setActive(true)
        logger.log(TAG, "Session onResume")
    }

    /**
     * Notify the engine to stop the current load.
     */
    fun stopLoading() {
        session?.stop()
    }

    /**
     * This method forces the layer type to hardware, which enables hardware rendering.
     */
    private fun setHardwareRendering() {
        geckoView?.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
    }

    /**
     * This method sets the layer type to none.
     */
    private fun setNormalRendering() {
        geckoView?.setLayerType(View.LAYER_TYPE_NONE, null)
    }

    /**
     * This method forces the layer type to software, which disables hardware rendering.
     */
    fun setSoftwareRendering() {
        geckoView?.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    }

    /**
     * Sets the current rendering color of the view. The modes are normal rendering, inverted
     * rendering, grayscale rendering, and inverted grayscale rendering.
     */
    private fun setColorMode(mode: RenderingMode) {
        invertPage = false
        when (mode) {
            RenderingMode.NORMAL -> {
                paint.colorFilter = null
                setNormalRendering()
                invertPage = false
            }
            RenderingMode.INVERTED -> {
                paint.colorFilter = ColorMatrixColorFilter(negativeColorArray)
                setHardwareRendering()
                invertPage = true
            }
            RenderingMode.GRAYSCALE -> {
                val cm = ColorMatrix()
                cm.setSaturation(0f)
                paint.colorFilter = ColorMatrixColorFilter(cm)
                setHardwareRendering()
            }
            RenderingMode.INVERTED_GRAYSCALE -> {
                val matrix = ColorMatrix()
                matrix.set(negativeColorArray)
                val matrixGray = ColorMatrix()
                matrixGray.setSaturation(0f)
                val concat = ColorMatrix()
                concat.setConcat(matrix, matrixGray)
                paint.colorFilter = ColorMatrixColorFilter(concat)
                setHardwareRendering()
                invertPage = true
            }
            RenderingMode.INCREASE_CONTRAST -> {
                paint.colorFilter = ColorMatrixColorFilter(increaseContrastColorArray)
                setHardwareRendering()
            }
        }
    }

    /**
     * Pauses the current session (the engine suspends background sessions automatically).
     */
    fun pauseTimers() {
        logger.log(TAG, "Pausing session")
    }

    /**
     * Resumes the current session.
     */
    fun resumeTimers() {
        logger.log(TAG, "Resuming session")
    }

    /**
     * Requests focus down on the view if the view does not already have focus.
     */
    fun requestFocus() {
        if (geckoView?.hasFocus() == false) {
            geckoView?.requestFocus()
        }
    }

    /**
     * Sets the visibility of the view to either View.GONE, View.VISIBLE, or View.INVISIBLE.
     */
    fun setVisibility(visible: Int) {
        geckoView?.visibility = visible
    }

    /**
     * Tells the engine to reload the current page.
     */
    fun reload() {
        if (!proxyUtils.isProxyReady(activity)) {
            return
        }
        AbsoluteWebClient.reloadIncludingErrorPage(session)
    }

    /**
     * Finds all the instances of the text passed to this method and highlights them.
     */
    fun find(text: String): FindResults {
        val finder = session?.finder
        finder?.find(text, GeckoSession.FINDER_FIND_FORWARD)

        return object : FindResults {
            override fun nextResult() {
                finder?.find(text, GeckoSession.FINDER_FIND_FORWARD)
            }

            override fun previousResult() {
                finder?.find(text, GeckoSession.FINDER_FIND_BACKWARDS)
            }

            override fun clearResults() {
                finder?.clear()
            }
        }
    }

    /**
     * Notify the tab to shutdown and destroy its session.
     */
    fun onDestroy() {
        networkDisposable.dispose()
        session?.let { session ->
            geckoView?.let { view ->
                (view.parent as? ViewGroup)?.removeView(view)
                view.releaseSession()
            }
            session.close()
        }
        session = null
        geckoView = null
    }

    /**
     * Tell the engine to navigate backwards in its history.
     */
    fun goBack() {
        if (url.contains("about:blank")) {
            session?.goBack()
            session?.goBack()
        } else {
            session?.goBack()
        }
    }

    /**
     * Tell the engine to navigate forwards in its history.
     */
    fun goForward() {
        session?.goForward()
    }

    /**
     * Notifies the engine whether the network is available or not.
     */
    private fun setNetworkAvailable(isAvailable: Boolean) {
        if (isAvailable) {
            session?.setActive(isForegroundTab)
        }
    }

    fun createWebPagePrint(geckoView: GeckoView) {
        session?.printPageContent()
    }

    /**
     * Starts the Android print dialog for a PDF stream produced by the engine.
     */
    internal fun printPdf(pdfStream: InputStream) {
        val printManager = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val printAdapter: PrintDocumentAdapter = GeckoViewPrintDocumentAdapter(pdfStream, activity)
        val builder = PrintAttributes.Builder()
        builder.setMediaSize(PrintAttributes.MediaSize.ISO_A5)
        val printJob: PrintJob = printManager.print("Document", printAdapter, builder.build())
        if (printJob.isCompleted()) {
            Toast.makeText(activity, android.R.string.yes, Toast.LENGTH_LONG).show()
        } else if (printJob.isFailed()) {
            Toast.makeText(activity, android.R.string.no, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Handles a long click on the page and delegates the URL to the proper dialog.
     */
    internal fun longClickPage(
            linkUrl: String?,
            imageUrl: String?,
            isImage: Boolean,
            isSpecialPage: Boolean = false
    ) {
        val currentUrl = url
        if (isSpecialPage) {
            if (currentUrl.isBookmarkUrl()) {
                linkUrl?.let { dialogBuilder.showLongPressedDialogForBookmarkUrl(activity, uiController, it) }
            } else if (currentUrl.isDownloadsUrl()) {
                linkUrl?.let { dialogBuilder.showLongPressedDialogForDownloadUrl(activity, uiController, it) }
            }
            return
        }

        if (linkUrl == null && imageUrl == null) {
            return
        }

        if (isImage && imageUrl != null) {
            dialogBuilder.showLongPressImageDialog(activity, uiController, imageUrl, imageUrl, userAgent)
        } else if (linkUrl != null) {
            dialogBuilder.showLongPressLinkDialog(activity, uiController, linkUrl)
        }
    }

    /**
     * GeckoView does not expose JavaScript evaluation to the embedding application, so the
     * callback always receives null. Kept so the UI code that used to inject scripts still works.
     */
    fun evaluateJavascript(script: String, callback: ((String?) -> Unit)? = null) {
        callback?.invoke(null)
    }

    /**
     * Determines whether or not the engine can go backward.
     */
    fun canGoBack(): Boolean = AbsoluteWebClient.sessionCanGoBack

    /**
     * Determine whether or not the engine can go forward.
     */
    fun canGoForward(): Boolean = AbsoluteWebClient.sessionCanGoForward

    /**
     * Loads the URL in the tab. If the proxy settings are still initializing, then the URL will
     * not load as it is necessary to have the settings initialized before a load occurs.
     */
    fun loadUrl(url: String) {
        if (!proxyUtils.isProxyReady(activity)) {
            return
        }
        // HTTPS-Only is enforced in AbsoluteWebClient.onLoadRequest so that redirects and link
        // clicks are covered as well. Loading the URL here unchanged avoids double upgrades.
        val targetUrl = url
        session?.load(
                GeckoSession.Loader()
                        .uri(targetUrl)
                        .additionalHeaders(requestHeaders)
        )
    }

    /**
     * The OnTouchListener used to get scroll events and show/hide the action bar when the page is
     * scrolled up/down.
     */
    private inner class TouchListener : OnTouchListener {

        internal var location: Float = 0f
        internal var y: Float = 0f
        internal var action: Int = 0

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View?, arg1: MotionEvent): Boolean {
            if (view == null) return false

            if (!view.hasFocus()) {
                view.requestFocus()
            }
            action = arg1.action
            y = arg1.y
            if (action == MotionEvent.ACTION_DOWN) {
                location = y
            } else if (action == MotionEvent.ACTION_UP) {
                val distance = y - location
                if (distance > SCROLL_UP_THRESHOLD && view.scrollY < SCROLL_UP_THRESHOLD) {
                    uiController.showActionBar()
                } else if (distance < -SCROLL_UP_THRESHOLD) {
                    uiController.hideActionBar()
                }
                location = 0f
            }
            gestureDetector.onTouchEvent(arg1)

            return false
        }
    }

    /**
     * The [SimpleOnGestureListener] used by the [TouchListener] in order to delegate show/hide
     * events to the action bar when the user flings the page.
     */
    private inner class CustomGestureListener : SimpleOnGestureListener() {

        override fun onFling(
            e1: MotionEvent?,
            e2: MotionEvent,
            velocityX: Float,
            velocityY: Float
        ): Boolean {
            val power = (velocityY * 100 / maxFling).toInt()
            if (power < -10) {
                uiController.hideActionBar()
            } else if (power > 15) {
                uiController.showActionBar()
            }
            return super.onFling(e1, e2, velocityX, velocityY)
        }
    }

    companion object {

        private const val TAG = "AbsoluteView"

        const val HEADER_REQUESTED_WITH = "X-Requested-With"
        const val HEADER_WAP_PROFILE = "X-Wap-Profile"
        private const val HEADER_DNT = "DNT"
        private const val HEADER_SAVEDATA = "Save-Data"

        internal const val KEY_SESSION_STATE = "GECKO_SESSION_STATE"
        internal const val KEY_URL = "URL_KEY"

        private val SCROLL_UP_THRESHOLD = Utils.dpToPx(10f)

        private val negativeColorArray = floatArrayOf(
                -1.0f, 0f, 0f, 0f, 255f, // red
                0f, -1.0f, 0f, 0f, 255f, // green
                0f, 0f, -1.0f, 0f, 255f, // blue
                0f, 0f, 0f, 1.0f, 0f // alpha
        )
        private val increaseContrastColorArray = floatArrayOf(
                2.0f, 0f, 0f, 0f, -160f, // red
                0f, 2.0f, 0f, 0f, -160f, // green
                0f, 0f, 2.0f, 0f, -160f, // blue
                0f, 0f, 0f, 1.0f, 0f // alpha
        )
    }
}

/**
 * Small holder for the user agent mode constants, kept here so the tab does not have to import
 * [org.mozilla.geckoview.GeckoSessionSettings] in multiple places.
 */
private object GeckoSessionSettingsConstants {
    const val USER_AGENT_MODE_DESKTOP = org.mozilla.geckoview.GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
    const val USER_AGENT_MODE_MOBILE = org.mozilla.geckoview.GeckoSessionSettings.USER_AGENT_MODE_MOBILE
}
