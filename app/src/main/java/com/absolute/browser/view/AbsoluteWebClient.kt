package com.absolute.browser.view

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.webkit.URLUtil
import android.widget.Toast
import com.absolute.browser.R
import com.absolute.browser.adblock.AdBlocker
import com.absolute.browser.adblock.allowlist.AllowListModel
import com.absolute.browser.controller.UIController
import com.absolute.browser.di.injector
import com.absolute.browser.download.DownloadHandler
import com.absolute.browser.download.copyToWithProgress
import com.absolute.browser.favicon.FaviconModel
import com.absolute.browser.log.Logger
import com.absolute.browser.preference.UserPreferences
import com.absolute.browser.security.SitePermissionStore
import com.absolute.browser.security.SiteSecurity
import com.absolute.browser.ssl.SslState
import com.absolute.browser.utils.IntentUtils
import com.absolute.browser.utils.ProxyUtils
import com.absolute.browser.utils.isSpecialUrl
import com.absolute.browser.webextension.ExtensionInstaller
import io.reactivex.Observable
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import io.reactivex.subjects.PublishSubject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.io.FileOutputStream
import java.security.cert.X509Certificate
import javax.inject.Inject

/**
 * Translates the [GeckoSession] delegates callbacks into the events the browser UI understands.
 *
 * This replaces the old `WebViewClient` based implementation.
 */
class AbsoluteWebClient(
        private val activity: Activity,
        private val AbsoluteView: AbsoluteView
) {

    private val uiController: UIController
    private val intentUtils = IntentUtils(activity)

    @Inject internal lateinit var proxyUtils: ProxyUtils
    @Inject internal lateinit var userPreferences: UserPreferences
    @Inject internal lateinit var whitelistModel: AllowListModel
    @Inject internal lateinit var logger: Logger
    @Inject internal lateinit var downloadHandler: DownloadHandler
    @Inject internal lateinit var faviconModel: FaviconModel

    /** Pending site-icon download for the current page; cancelled when navigation restarts. */
    private var faviconRequest: Disposable? = null

    private var adBlock: AdBlocker
    private var whitelistIntent = false

    var currentProgress: Int = 100
        private set

    var currentUrl: String = ""
        private set

    var sessionCanGoBack: Boolean = false
        private set

    var sessionCanGoForward: Boolean = false
        private set

    var sessionState: GeckoSession.SessionState? = null
        private set

    var sslState: SslState = SslState.None
        private set(value) {
            sslStateSubject.onNext(value)
            field = value
        }

    /**
     * Certificate reported by GeckoView for the current page, if any.
     */
    var certificate: X509Certificate? = null
        private set

    /**
     * Origin (`scheme://host[:port]`) the current [sslState] and [certificate] belong to.
     *
     * GeckoView fires `onSecurityChange` asynchronously and does not guarantee that it always
     * arrives before the UI asks for the lock state. Keeping the origin lets the UI reject a
     * `SslState.Valid` left over from the previous page.
     */
    var securityOrigin: String? = null
        private set

    /** True when the current HTTPS page loaded at least one insecure element. */
    var mixedContent: Boolean = false
        private set

    /** True when the current page failed because of an invalid, expired or untrusted certificate. */
    var certificateError: Boolean = false
        private set

    /** True when GeckoView Safe Browsing blocked the current page. */
    var dangerousSite: Boolean = false
        private set

    private val sitePermissionStore by lazy { SitePermissionStore(activity) }

    /**
     * Original HTTP URL when the current navigation was upgraded by HTTPS-Only mode. It is used to
     * offer a fallback when the HTTPS version of the site cannot be reached.
     */
    private var pendingUpgradeFrom: String? = null
    private var pendingUpgradeTo: String? = null

    /**
     * Set after the user chooses to continue over HTTP. Redirects and meta-refreshes of that
     * navigation are then allowed to stay on HTTP instead of triggering the fallback again.
     */
    private var httpFallbackAllowed = false

    /**
     * True while the document shown is our own `data:` error page. GeckoView reports that internal
     * document through the normal navigation callbacks; it must never replace the address or the
     * lock of the failed site.
     */
    private var showingErrorPage = false

    /** Last page that finished loading successfully; target of the error page's "back to safety". */
    private var lastSafeUrl: String? = null

    /** Target of the error page's "proceed anyway" action, when it does not need a certificate exception. */
    private var pendingUnsafeProceedUrl: String? = null

    /** URL of the site whose security error page is currently displayed. */
    private var errorPageFailedUrl: String? = null

    private enum class ErrorPageAction {
        /** Accept a temporary certificate exception, then load the failed URL again. */
        CERTIFICATE_EXCEPTION,
        /** Load [pendingUnsafeProceedUrl], e.g. the HTTP version after an HTTPS-Only failure. */
        LOAD_UNSAFE,
        /** No way to reach the site; the page only offers going back. */
        NONE
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var upgradeTimeout: Runnable? = null

    private val sslStateSubject: PublishSubject<SslState> = PublishSubject.create()

    init {
        activity.injector.inject(this)
        uiController = activity as UIController
        adBlock = chooseAdBlocker()
    }

    /**
     * True when [sslState]/[certificate] describe the same origin as [url]. A state from another
     * origin must never be used to paint the lock of the page currently shown.
     */
    fun hasSecurityStateFor(url: String?): Boolean {
        val origin = SiteSecurity.originOf(url) ?: return false
        val stateOrigin = securityOrigin ?: return false
        return originsMatch(stateOrigin, origin)
    }

    /**
     * Drops every security flag and remembers [url]'s origin for the navigation that is starting.
     *
     * The origin is adopted immediately so that an `onSecurityChange` which arrives before
     * `onLocationChange` is not discarded.
     */
    private fun resetSecurityStateFor(url: String?) {
        securityOrigin = SiteSecurity.originOf(url)
        mixedContent = false
        certificateError = false
        dangerousSite = false
        certificate = null
        sslState = SslState.None
    }

    private fun originsMatch(first: String, second: String): Boolean =
        SiteSecurity.originOf(first) == SiteSecurity.originOf(second)

    /**
     * Builds the [SslState.Invalid] used for pages GeckoView refused to validate. The platform
     * `SslError` is only carried for compatibility with the existing UI; the real reason is kept in
     * [certificateError] and [dangerousSite].
     */
    private fun invalidSslState(): SslState {
        val currentCertificate = certificate ?: return SslState.None
        return SslState.Invalid(
            android.net.http.SslError(
                android.net.http.SslError.SSL_UNTRUSTED,
                currentCertificate
            )
        )
    }

    fun attach(session: GeckoSession) {
        session.progressDelegate = progressDelegate
        session.contentDelegate = contentDelegate
        session.navigationDelegate = navigationDelegate
        session.printDelegate = printDelegate
    }

    fun sslStateObservable(): Observable<SslState> = sslStateSubject.hide()

    fun updatePreferences() {
        adBlock = chooseAdBlocker()
    }

    fun setWhitelist(a: Boolean) {
        whitelistIntent = a
    }

    /** Allows plain HTTP for the rest of this navigation after an HTTPS-Only fallback. */
    fun allowHttpFallbackForNavigation() {
        httpFallbackAllowed = true
    }

    fun reloadIncludingErrorPage(session: GeckoSession?) {
        session?.reload()
    }

    private fun chooseAdBlocker(): AdBlocker = if (userPreferences.adBlockEnabled) {
        activity.injector.provideBloomFilterAdBlocker()
    } else {
        activity.injector.provideNoOpAdBlocker()
    }

    private fun shouldRequestBeBlocked(pageUrl: String, requestUrl: String) =
            !whitelistIntent && !whitelistModel.isUrlAllowedAds(pageUrl) && adBlock.isAd(requestUrl)

    private fun stringContainsItemFromList(inputStr: String, items: Array<String>): Boolean {
        for (i in items.indices) {
            if (inputStr.contains(items[i])) {
                return true
            }
        }
        return false
    }

    private val progressDelegate = object : GeckoSession.ProgressDelegate {

        override fun onPageStart(session: GeckoSession, url: String) {
            // An action link inside our error page is not a real document.
            if (url.startsWith(ERROR_PAGE_SCHEME)) return
            // The internal error page replaces the document but not the address of the failed
            // site, so the security state of that site must be preserved.
            if (showingErrorPage && url.startsWith("data:")) return
            showingErrorPage = false
            pendingUnsafeProceedUrl = null
            errorPageFailedUrl = null
            currentUrl = url
            // Never show the lock state of the previous page while the new one is loading.
            resetSecurityStateFor(url)
            AbsoluteView.titleInfo.setFavicon(null)
            faviconRequest?.dispose()
            session.settings.allowJavascript = userPreferences.javaScriptEnabled

            if (AbsoluteView.isShown) {
                uiController.updateUrl(url, true)
                uiController.showActionBar()
            }
            uiController.tabChanged(AbsoluteView)
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            if (success) {
                cancelUpgradeTimeout()
                pendingUpgradeFrom = null
                pendingUpgradeTo = null
                // Remember the last page that really loaded, for the "back to safety" action of
                // security error pages. The internal data: document must not replace it.
                if (!showingErrorPage && SiteSecurity.originOf(currentUrl) != null) {
                    lastSafeUrl = currentUrl
                }
                uiController.updateUrl(currentUrl, false)
                // Fetch the real site icon so tab cards show the site logo, not a generic glyph.
                loadSiteIcon(currentUrl)
                // Refresh the preview of the card in the tab switcher. The old preview is kept
                // while loading, so a card never briefly loses its content.
                if (AbsoluteView.isForegroundTab) {
                    AbsoluteView.requestThumbnailCaptureDelayed()
                }
            }
            uiController.setBackButtonEnabled(sessionCanGoBack)
            uiController.setForwardButtonEnabled(sessionCanGoForward)
            uiController.tabChanged(AbsoluteView)
        }

        override fun onProgressChange(session: GeckoSession, progress: Int) {
            currentProgress = progress
            if (AbsoluteView.isShown) {
                uiController.updateProgress(progress)
            }
        }

        override fun onSecurityChange(
                session: GeckoSession,
                securityInfo: GeckoSession.ProgressDelegate.SecurityInformation
        ) {
            // The document on screen is our own error page: its (empty) security information must
            // not overwrite the failure recorded for the site in the address bar.
            if (showingErrorPage) return

            val reportedOrigin = SiteSecurity.originOf(securityInfo.origin)
                    ?: securityOrigin
                    ?: SiteSecurity.originOf(currentUrl)

            // Adopt the origin reported for this document. A stale callback for an origin that is
            // no longer displayed must not repaint the lock of the current page.
            val displayedOrigin = SiteSecurity.originOf(currentUrl)
            if (reportedOrigin != null && displayedOrigin != null &&
                    !originsMatch(reportedOrigin, displayedOrigin)) {
                return
            }

            securityOrigin = reportedOrigin
            certificate = securityInfo.certificate
            mixedContent =
                    securityInfo.mixedModeActive ==
                        GeckoSession.ProgressDelegate.SecurityInformation.CONTENT_LOADED ||
                    securityInfo.mixedModePassive ==
                        GeckoSession.ProgressDelegate.SecurityInformation.CONTENT_LOADED
            val httpsBroken = SiteSecurity.isHttps(currentUrl) &&
                    (!securityInfo.isSecure || securityInfo.isException)
            // A late security callback for an error page must not erase a certificate or Safe
            // Browsing failure recorded by `onLoadError`. `onPageStart` clears both flags.
            certificateError = certificateError || httpsBroken

            sslState = when {
                httpsBroken -> invalidSslState()
                securityInfo.isSecure -> SslState.Valid
                else -> SslState.None
            }
        }

        override fun onSessionStateChange(session: GeckoSession, state: GeckoSession.SessionState) {
            sessionState = state
        }
    }

    private val contentDelegate = object : GeckoSession.ContentDelegate {

        override fun onTitleChange(session: GeckoSession, title: String?) {
            AbsoluteView.titleInfo.setTitle(
                    if (title.isNullOrEmpty()) activity.getString(R.string.untitled) else title
            )
            uiController.tabChanged(AbsoluteView)
            if (!AbsoluteView.isIncognito) {
                uiController.updateHistory(title, currentUrl)
            }
        }

        override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
            logger.log(
                TAG,
                "externalResponse uri=${response.uri} headers=${response.headers} hasBody=${response.body != null}"
            )
            val uri = response.uri
            val mimeType = (response.headers["Content-Type"] ?: "application/octet-stream").substringBefore(';').trim()
            val disposition = response.headers["Content-Disposition"]
            val contentLength = response.headers["Content-Length"]?.toLongOrNull() ?: 0L
            val requestedName = DownloadHandler.getFileNameFromURL(uri, disposition, mimeType)
            // Extensions downloaded from addons.mozilla.org are installed right away instead of
            // being saved as another file in the Downloads folder.
            if (ExtensionInstaller.isExtensionDownload(uri, mimeType, requestedName)) {
                ExtensionInstaller.installFromResponse(activity, response)
                return
            }
            val sizeStr = if (contentLength > 0) android.text.format.Formatter.formatFileSize(activity, contentLength) else ""
            val domain = try { Uri.parse(uri).host ?: "" } catch (e: Exception) { "" }

            activity.runOnUiThread {
                if (activity is com.absolute.browser.browser.activity.BrowserActivity) {
                    activity.showDownloadWarningDialog(
                        fileName = requestedName,
                        downloadSize = sizeStr,
                        domain = domain
                    ) {
                        saveDownload(response)
                    }
                } else {
                    saveDownload(response)
                }
            }
        }

        override fun onContextMenu(
                session: GeckoSession,
                screenX: Int,
                screenY: Int,
                element: GeckoSession.ContentDelegate.ContextElement
        ) {
            val isImage = element.type == GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE
            AbsoluteView.longClickPage(
                    linkUrl = element.linkUri,
                    imageUrl = if (isImage) (element.srcUri ?: element.linkUri) else null,
                    isImage = isImage,
                    isSpecialPage = currentUrl.isSpecialUrl()
            )
        }

        override fun onCrash(session: GeckoSession) {
            logger.log(TAG, "GeckoSession crashed, reloading the current page")
            session.reload()
        }

        override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
            // Fullscreen media is handled by the engine surface, nothing to do here for now.
        }
    }

    private val navigationDelegate = object : GeckoSession.NavigationDelegate {

        override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
        ) {
            if (url != null) {
                // Keep the failed site's address and lock while its error page is displayed.
                if (showingErrorPage && url.startsWith("data:")) return
                // Navigation to an action link is handled by onLoadRequest and must not replace
                // the address of the failed site.
                if (url.startsWith(ERROR_PAGE_SCHEME)) return
                val origin = SiteSecurity.originOf(url)
                val previousOrigin = securityOrigin
                // Same-origin path/hash navigation keeps the certificate state. Anything else
                // (including a new host or scheme) invalidates it immediately.
                if (previousOrigin == null || origin == null || !originsMatch(previousOrigin, origin)) {
                    resetSecurityStateFor(url)
                }
                currentUrl = url
                if (AbsoluteView.isShown) {
                    uiController.updateUrl(url, false)
                }
            }
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            sessionCanGoBack = canGoBack
            uiController.setBackButtonEnabled(canGoBack)
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            sessionCanGoForward = canGoForward
            uiController.setForwardButtonEnabled(canGoForward)
        }

        override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
        ): GeckoResult<AllowOrDeny> {
            val url = request.uri

            if (url.startsWith("absolute:incognito")) {
                val uri = Uri.parse(url)
                val query = if (uri.isHierarchical) uri.getQueryParameter("q") else null
                activity.runOnUiThread {
                    val targetUri = if (!query.isNullOrBlank()) {
                        Uri.parse("https://www.google.com/search?sourceid=chrome&ie=UTF-8&q=" + java.net.URLEncoder.encode(query, "UTF-8"))
                    } else {
                        Uri.parse("https://www.google.com")
                    }
                    val intent = com.absolute.browser.IncognitoActivity.createIntent(activity, targetUri)
                    activity.startActivity(intent)
                }
                return GeckoResult.deny()
            }

            if (url.startsWith("absolute:ai")) {
                val uri = Uri.parse(url)
                val query = if (uri.isHierarchical) uri.getQueryParameter("q") ?: "" else ""
                activity.runOnUiThread {
                    val activeTab = uiController.getTabModel().currentTab
                    val title = activeTab?.title ?: ""
                    val currentUrl = activeTab?.url ?: ""
                    com.absolute.browser.ai.AbsolyAiDialog(
                        activity = activity,
                        initialQuery = query,
                        pageTitle = title,
                        pageUrl = currentUrl,
                        pageText = ""
                    ).show()
                }
                return GeckoResult.deny()
            }

            // Actions embedded in our own error pages. Handle them before clearing the error-page
            // state: GeckoView may report the action URL through the normal navigation callbacks
            // too.
            if (url.startsWith(ERROR_PAGE_SCHEME)) {
                handleErrorPageAction(session, url)
                return GeckoResult.deny()
            }

            // Any real navigation leaves the error document behind. Its data: URI is the only
            // navigation that belongs to the page we generated ourselves.
            if (!url.startsWith("data:")) {
                showingErrorPage = false
            }

            // Never apply the site block list or external-url resolution to our error document.
            if (showingErrorPage && url.startsWith("data:")) {
                return GeckoResult.allow()
            }

            // A navigation that is not the HTTPS-Only upgrade itself abandons the pending upgrade.
            if (pendingUpgradeTo != null && url != pendingUpgradeTo) {
                cancelUpgradeTimeout()
                pendingUpgradeFrom = null
                pendingUpgradeTo = null
            }

            // A real user navigation starts a new HTTPS-Only decision instead of inheriting the
            // temporary HTTP fallback of the previous page.
            if (request.hasUserGesture && !request.isRedirect) {
                httpFallbackAllowed = false
            }

            if (!proxyUtils.isProxyReady(activity)) {
                return GeckoResult.deny()
            }

            if (request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) {
                uiController.handleNewTab(com.absolute.browser.dialog.LightningDialogBuilder.NewTab.FOREGROUND, url, false)
                return GeckoResult.deny()
            }

            if (isBlockedBySiteList(url)) {
                uiController.updateUrl(url, false)
                return GeckoResult.deny()
            }

            // The ad blocker only filters subresources. Blocking a top-level document here could
            // deny the page itself (for example when its host happens to match a filter list),
            // which made some insecure sites impossible to open at all.

            if (handleExternalUrl(url)) {
                return GeckoResult.deny()
            }

            if (shouldUpgradeToHttps(request, url)) {
                val upgraded = SiteSecurity.upgradeToHttps(url)
                pendingUpgradeFrom = url
                pendingUpgradeTo = upgraded
                scheduleUpgradeTimeout(url, upgraded)
                session.load(GeckoSession.Loader().uri(upgraded))
                return GeckoResult.deny()
            }

            return GeckoResult.allow()
        }

        override fun onSubframeLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
        ): GeckoResult<AllowOrDeny> {
            return if (shouldRequestBeBlocked(currentUrl, request.uri)) {
                GeckoResult.deny()
            } else {
                GeckoResult.allow()
            }
        }

        override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError
        ): GeckoResult<String>? {
            // Errors caused by our own action links (denied navigations) must not touch the state
            // of the security warning that is still on screen.
            val requestedUrl = uri ?: currentUrl
            if (requestedUrl.startsWith(ERROR_PAGE_SCHEME) || requestedUrl.startsWith("data:")) {
                return null
            }
            cancelUpgradeTimeout()
            val failedUrl = uri ?: currentUrl
            currentUrl = failedUrl
            errorPageFailedUrl = failedUrl
            val failedOrigin = SiteSecurity.originOf(failedUrl)
            val upgradeFallback = pendingUpgradeFrom?.let { original ->
                val originalOrigin = SiteSecurity.originOf(original)
                originalOrigin != null && failedOrigin != null &&
                        originsMatch(originalOrigin, failedOrigin)
            } == true

            val host = SiteSecurity.hostOf(failedUrl)
            var failurePage: GeckoResult<String>? = null

            when {
                // HTTPS-Only could not reach the secure version of the site. Offer the fallback
                // instead of leaving the user on an error page.
                upgradeFallback && (error.category == WebRequestError.ERROR_CATEGORY_NETWORK ||
                        error.category == WebRequestError.ERROR_CATEGORY_SECURITY ||
                        error.code == WebRequestError.ERROR_HTTPS_ONLY) -> {
                    val original = pendingUpgradeFrom
                    val fallbackUrl = original ?: SiteSecurity.downgradeToHttp(failedUrl)
                    pendingUpgradeFrom = null
                    pendingUnsafeProceedUrl = fallbackUrl
                    failurePage = securityErrorPage(
                        activity.getString(R.string.security_https_only_failed_title),
                        activity.getString(R.string.security_https_only_failed_message, host),
                        ErrorPageAction.LOAD_UNSAFE
                    )
                    offerHttpsFallback(failedUrl, original)
                }
                error.code == WebRequestError.ERROR_HTTPS_ONLY -> {
                    val fallbackUrl = SiteSecurity.downgradeToHttp(failedUrl)
                    pendingUpgradeFrom = null
                    pendingUnsafeProceedUrl = fallbackUrl
                    failurePage = securityErrorPage(
                        activity.getString(R.string.security_https_only_failed_title),
                        activity.getString(R.string.security_https_only_failed_message, host),
                        ErrorPageAction.LOAD_UNSAFE
                    )
                    offerHttpsFallback(failedUrl, fallbackUrl)
                }
                // GeckoView does not validate the certificate, so `onSecurityChange` cannot be
                // trusted for this navigation. Mark the origin as broken by hand.
                error.category == WebRequestError.ERROR_CATEGORY_SECURITY -> {
                    securityOrigin = failedOrigin
                    certificate = error.certificate
                    certificateError = true
                    mixedContent = false
                    dangerousSite = false
                    sslState = invalidSslState()
                    pendingUpgradeFrom = null
                    pendingUnsafeProceedUrl = null
                    // The error document needs JavaScript to request the temporary certificate
                    // exception. It is our own trusted page and the user setting is restored on
                    // the next real navigation.
                    session.settings.allowJavascript = true
                    failurePage = securityErrorPage(
                        activity.getString(R.string.security_insecure_status),
                        activity.getString(R.string.security_insecure_reason_cert) +
                                "\n\n" +
                                activity.getString(R.string.security_recommendation),
                        ErrorPageAction.CERTIFICATE_EXCEPTION
                    )
                }
                error.category == WebRequestError.ERROR_CATEGORY_SAFEBROWSING -> {
                    securityOrigin = failedOrigin
                    certificateError = false
                    dangerousSite = true
                    sslState = invalidSslState()
                    pendingUpgradeFrom = null
                    pendingUnsafeProceedUrl = null
                    failurePage = securityErrorPage(
                        activity.getString(R.string.security_dangerous_title),
                        activity.getString(R.string.security_dangerous_message, host),
                        ErrorPageAction.NONE
                    )
                    showDangerousSiteWarning(failedUrl)
                }
                else -> {
                    pendingUpgradeFrom = null
                    // Returning null would leave the previous page rendered under the new
                    // address. A dedicated error document guarantees that the old content is
                    // gone.
                    failurePage = errorPage(
                        activity.getString(R.string.error_page_title),
                        activity.getString(R.string.error_page_message, host)
                    )
                }
            }

            uiController.updateUrl(currentUrl, false)
            return failurePage
        }

        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession> {
            uiController.handleNewTab(com.absolute.browser.dialog.LightningDialogBuilder.NewTab.FOREGROUND, uri, false)
            return GeckoResult.fromValue<GeckoSession>(null)
        }
    }

    private val printDelegate = object : GeckoSession.PrintDelegate {
        override fun onPrint(pdfStream: java.io.InputStream) {
            AbsoluteView.printPdf(pdfStream)
        }
    }

    /**
     * Builds a `data:` document shown instead of a page that could not be loaded safely.
     *
     * A custom document is required because GeckoView does not replace the previous page when
     * `onLoadError` returns null. The document carries the "back to safety" and, where possible,
     * "proceed anyway" actions requested by the user.
     */
    private fun securityErrorPage(
            title: String,
            message: String,
            action: ErrorPageAction
    ): GeckoResult<String> = buildErrorPage(title, message, "#d93025", action, showActions = true)

    private fun errorPage(title: String, message: String): GeckoResult<String> =
            buildErrorPage(title, message, "#8f8f96", ErrorPageAction.NONE, showActions = false)

    private fun buildErrorPage(
            title: String,
            message: String,
            accent: String,
            action: ErrorPageAction,
            showActions: Boolean
    ): GeckoResult<String> {
        val body = escapeHtml(message).replace("\n", "<br>")
        val backLabel = escapeHtml(activity.getString(R.string.error_page_back_to_safety))
        val proceedLabel = escapeHtml(activity.getString(R.string.error_page_proceed_unsafe))
        val proceedButton = when (action) {
            ErrorPageAction.CERTIFICATE_EXCEPTION ->
                "<button id=\"proceed\" class=\"btn danger\" onclick=\"proceedUnsafe()\">$proceedLabel</button>"
            ErrorPageAction.LOAD_UNSAFE ->
                "<a class=\"btn danger\" href=\"$ERROR_PAGE_PROCEED\">$proceedLabel</a>"
            ErrorPageAction.NONE -> ""
        }
        val actions = if (showActions) {
            """
                <div class="actions">
                    <a class="btn secondary" href="$ERROR_PAGE_BACK">$backLabel</a>
                    $proceedButton
                </div>
            """.trimIndent()
        } else {
            ""
        }
        val script = if (action == ErrorPageAction.CERTIFICATE_EXCEPTION) {
            """
                <script>
                    function proceedUnsafe() {
                        var button = document.getElementById('proceed');
                        button.disabled = true;
                        if (document.addCertException) {
                            document.addCertException(true).then(function () {
                                location.href = '$ERROR_PAGE_RELOAD';
                            }, function () {
                                button.disabled = false;
                                location.href = '$ERROR_PAGE_PROCEED';
                            });
                        } else {
                            location.href = '$ERROR_PAGE_PROCEED';
                        }
                    }
                </script>
            """.trimIndent()
        } else {
            ""
        }
        val html = """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <style>
                    html, body { margin: 0; height: 100%; }
                    body {
                        background: #1b1b1f;
                        color: #f2f2f5;
                        font-family: sans-serif;
                        display: flex;
                        align-items: center;
                        justify-content: center;
                        text-align: center;
                        padding: 24px;
                        box-sizing: border-box;
                    }
                    .content { max-width: 480px; }
                    .mark {
                        width: 48px; height: 48px; margin: 0 auto 20px;
                        border-radius: 50%;
                        border: 3px solid $accent;
                        display: flex; align-items: center; justify-content: center;
                        color: $accent; font-size: 26px; font-weight: bold;
                    }
                    h1 { font-size: 20px; font-weight: 600; margin: 0 0 12px; }
                    p { font-size: 15px; line-height: 1.5; margin: 0; color: #c7c7cc; }
                    .actions { margin-top: 28px; display: flex; flex-direction: column; gap: 10px; }
                    .btn {
                        display: block;
                        padding: 13px 18px;
                        border-radius: 24px;
                        border: 1px solid transparent;
                        font-size: 15px;
                        font-weight: 600;
                        text-decoration: none;
                        cursor: pointer;
                    }
                    .btn.secondary { background: #303036; color: #f2f2f5; }
                    .btn.danger { background: transparent; border-color: $accent; color: $accent; }
                    .btn:disabled { opacity: 0.5; }
                </style>
            </head>
            <body>
                <div class="content">
                    <div class="mark">!</div>
                    <h1>${escapeHtml(title)}</h1>
                    <p>$body</p>
                    $actions
                </div>
                $script
            </body>
            </html>
        """.trimIndent()
        showingErrorPage = true
        return GeckoResult.fromValue("data:text/html;charset=utf-8," + Uri.encode(html))
    }

    private fun escapeHtml(value: String): String = value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")

    /**
     * Handles the actions embedded in our own error pages.
     */
    private fun handleErrorPageAction(session: GeckoSession, url: String) {
        // Run the actual navigation after the current navigation request has been resolved.
        // Loading synchronously from onLoadRequest races with GeckoView's own navigation state
        // machine and makes it report the action URL as the new page address.
        when {
            url.startsWith(ERROR_PAGE_BACK) -> {
                pendingUnsafeProceedUrl = null
                val target = lastSafeUrl
                val canGoBack = sessionCanGoBack
                mainHandler.post {
                    when {
                        target != null -> session.load(GeckoSession.Loader().uri(target))
                        canGoBack -> session.goBack()
                        else -> session.load(GeckoSession.Loader().uri("about:blank"))
                    }
                }
            }
            url.startsWith(ERROR_PAGE_RELOAD) -> {
                // A temporary certificate exception was accepted; load the actual site again
                // instead of reloading the internal data: document. `currentUrl` may already be
                // the action URL by now, so use the recorded failed URL.
                val target = errorPageFailedUrl
                if (target != null && SiteSecurity.originOf(target) != null) {
                    mainHandler.post { session.load(GeckoSession.Loader().uri(target)) }
                }
            }
            url.startsWith(ERROR_PAGE_PROCEED) -> {
                val target = pendingUnsafeProceedUrl
                if (target == null) {
                    Toast.makeText(
                        activity,
                        R.string.error_page_proceed_unavailable,
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    pendingUnsafeProceedUrl = null
                    httpFallbackAllowed = true
                    if (SiteSecurity.isHttp(target)) {
                        // The user explicitly chose HTTP for this host; do not ask again.
                        sitePermissionStore.exemptHttpsOnly(SiteSecurity.hostOf(target))
                    }
                    mainHandler.post { session.load(GeckoSession.Loader().uri(target)) }
                }
            }
        }
    }

    /**
     * Checks if the url is present in the user configured block list.
     */
    private fun isBlockedBySiteList(url: String): Boolean {
        val siteBlockChoice = userPreferences.siteBlockChoice
        val configured = userPreferences.siteBlockNames
        if (configured.isEmpty()) {
            return false
        }
        val items = configured.split(", ", ",", "\n")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toTypedArray()
        if (items.isEmpty()) {
            return false
        }
        if (url.contains("resource://android/assets") || url.contains("about:blank")) {
            return false
        }
        val contains = stringContainsItemFromList(url, items)
        return when (siteBlockChoice) {
            com.absolute.browser.browser.SiteBlockChoice.WHITELIST -> !contains
            com.absolute.browser.browser.SiteBlockChoice.BLACKLIST -> contains
            else -> false
        }
    }

    /**
     * Handles urls that should be opened outside of the browser (mail, phone, apps, files).
     *
     * @return true if the url was handled elsewhere and should not be loaded.
     */
    private fun handleExternalUrl(url: String): Boolean {
        if (!URLUtil.isNetworkUrl(url) && !URLUtil.isFileUrl(url) &&
                !URLUtil.isAboutUrl(url) && !URLUtil.isDataUrl(url)) {
            if (url.startsWith("mailto:") || url.startsWith("tel:") ||
                    url.startsWith("intent://") || url.contains("://oauth")) {
                intentUtils.startActivityForUrl(null, url)
                return true
            }
        }
        return false
    }

    /**
     * Decides whether a top-level navigation should be upgraded to HTTPS by HTTPS-Only mode.
     */
    private fun shouldUpgradeToHttps(
            request: GeckoSession.NavigationDelegate.LoadRequest,
            url: String
    ): Boolean {
        if (!userPreferences.forceHTTPSenabled) return false
        if (httpFallbackAllowed) return false
        if (request.target != GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT) return false
        // Never upgrade redirects: a server that redirects HTTPS back to HTTP would otherwise
        // create an endless upgrade loop.
        if (request.isRedirect) return false
        if (!SiteSecurity.isHttp(url)) return false
        val host = SiteSecurity.hostOf(url)
        if (sitePermissionStore.isHttpsOnlyExempt(host)) {
            // Exempt sites often redirect to other plain-HTTP hosts. Keep this navigation on HTTP
            // instead of showing the fallback dialog for every redirect.
            httpFallbackAllowed = true
            return false
        }
        return true
    }

    /**
     * Some hosts neither support HTTPS nor fail fast, so the navigation would spin forever.
     * After a short grace period the browser stops waiting and offers the HTTP fallback.
     */
    private fun scheduleUpgradeTimeout(originalUrl: String, upgradedUrl: String) {
        cancelUpgradeTimeout()
        val timeout = Runnable {
            if (pendingUpgradeFrom == originalUrl) {
                pendingUpgradeFrom = null
                pendingUpgradeTo = null
                upgradeTimeout = null
                AbsoluteView.stopLoading()
                offerHttpsFallback(upgradedUrl, originalUrl)
            }
        }
        upgradeTimeout = timeout
        mainHandler.postDelayed(timeout, HTTPS_UPGRADE_TIMEOUT_MS)
    }

    private fun cancelUpgradeTimeout() {
        upgradeTimeout?.let { mainHandler.removeCallbacks(it) }
        upgradeTimeout = null
    }

    /**
     * Asks the activity to show the HTTPS-Only fallback dialog. Continuing grants a persistent
     * per-host exemption and loads the original HTTP URL.
     */
    private fun offerHttpsFallback(failedUrl: String, originalUrl: String?) {
        val httpUrl = originalUrl ?: SiteSecurity.downgradeToHttp(failedUrl)
        val host = SiteSecurity.hostOf(httpUrl)
        val browser = activity as? com.absolute.browser.browser.activity.BrowserActivity ?: return
        activity.runOnUiThread {
            browser.showHttpsOnlyFallbackDialog(host, httpUrl, AbsoluteView)
        }
    }

    private fun showDangerousSiteWarning(url: String) {
        val host = SiteSecurity.hostOf(url)
        val browser = activity as? com.absolute.browser.browser.activity.BrowserActivity ?: return
        activity.runOnUiThread {
            browser.showDangerousSiteWarning(host)
        }
    }

    /**
     * Downloads the site logo for the tab card and toolbar. Runs at most once per finished page
     * and is cancelled as soon as a new navigation starts.
     */
    private fun loadSiteIcon(url: String) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return
        }
        faviconRequest?.dispose()
        val expectedUrl = url
        faviconRequest = faviconModel.fetchFaviconForUrl(url)
            .subscribeOn(Schedulers.io())
            .subscribe({ bitmap ->
                if (bitmap == null || currentUrl != expectedUrl) {
                    return@subscribe
                }
                mainHandler.post {
                    if (currentUrl == expectedUrl && AbsoluteView.titleInfo.getFavicon() == null) {
                        AbsoluteView.titleInfo.setFavicon(bitmap)
                        faviconRequest?.dispose()
                        faviconRequest = null
                        uiController.tabChanged(AbsoluteView)
                    }
                }
            }, {
                // A missing icon is not an error worth bothering the user about.
            })
    }

    /**
     * Persists the response of a download to the public Downloads collection asynchronously with live progress.
     */
    private fun saveDownload(response: WebResponse) {
        io.reactivex.Completable.fromAction {
            val uri = response.uri
            val mimeType = (response.headers["Content-Type"] ?: "application/octet-stream")
                .substringBefore(';')
                .trim()
            val disposition = response.headers["Content-Disposition"]
            val contentLength = response.headers["Content-Length"]?.toLongOrNull() ?: 0L
            val requestedName = DownloadHandler.getFileNameFromURL(uri, disposition, mimeType)
            val downloadId = java.util.UUID.randomUUID().toString()

            com.absolute.browser.download.ActiveDownloadTracker.startTask(downloadId, requestedName, contentLength)

            try {
                val body = response.body ?: run {
                    com.absolute.browser.download.ActiveDownloadTracker.finishTask(downloadId, false)
                    return@fromAction
                }
                var fileName = requestedName
                var filePath: String
                var byteCount = 0L

                activity.runOnUiThread {
                    if (activity is com.absolute.browser.browser.activity.BrowserActivity) {
                        activity.showDownloadBanner(requestedName)
                    } else {
                        Toast.makeText(activity, R.string.download_pending, Toast.LENGTH_SHORT).show()
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, requestedName)
                        put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    val destination = activity.contentResolver
                            .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (destination != null) {
                        activity.contentResolver.openOutputStream(destination)?.use { output ->
                            byteCount = body.copyToWithProgress(
                                output = output,
                                id = downloadId,
                                totalBytes = contentLength
                            )
                        }
                        filePath = queryFilePath(destination)
                            ?: File(
                                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                                requestedName
                            ).absolutePath
                        fileName = File(filePath).name
                    } else {
                        com.absolute.browser.download.ActiveDownloadTracker.finishTask(downloadId, false)
                        activity.runOnUiThread {
                            Toast.makeText(activity, R.string.download_failed, Toast.LENGTH_LONG).show()
                        }
                        return@fromAction
                    }
                } else {
                    val dir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                            ?: Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    if (!dir.exists()) dir.mkdirs()
                    fileName = uniqueFileName(dir, requestedName)
                    val file = File(dir, fileName)
                    FileOutputStream(file).use { output ->
                        byteCount = body.copyToWithProgress(
                            output = output,
                            id = downloadId,
                            totalBytes = contentLength
                        )
                    }
                    filePath = file.absolutePath
                    MediaScannerConnection.scanFile(activity, arrayOf(filePath), arrayOf(mimeType), null)
                }

                com.absolute.browser.download.ActiveDownloadTracker.finishTask(downloadId, true)

                downloadHandler.recordDownload(
                    url = uri,
                    fileName = fileName,
                    contentSize = android.text.format.Formatter.formatFileSize(activity, byteCount),
                    mimeType = mimeType,
                    filePath = filePath
                )
                activity.runOnUiThread {
                    Toast.makeText(activity, R.string.download_successful, Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                com.absolute.browser.download.ActiveDownloadTracker.finishTask(downloadId, false)
                logger.log(TAG, "Unable to save download", e)
                activity.runOnUiThread {
                    Toast.makeText(activity, R.string.download_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
            .subscribeOn(io.reactivex.schedulers.Schedulers.io())
            .subscribe({}, { throwable ->
                logger.log(TAG, "Unable to save download", throwable)
            })
    }

    /**
     * Resolves the on-disk path for a MediaStore download entry.
     */
    private fun queryFilePath(uri: Uri): String? = try {
        activity.contentResolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DATA),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }

    /**
     * Returns a file name which does not collide with an existing file in [directory].
     */
    private fun uniqueFileName(directory: File, name: String): String {
        var candidate = name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var index = 1
        while (File(directory, candidate).exists()) {
            candidate = "$base ($index)$extension"
            index++
        }
        return candidate
    }

    companion object {
        private const val TAG = "AbsoluteWebClient"
        private const val HTTPS_UPGRADE_TIMEOUT_MS = 12_000L

        private const val ERROR_PAGE_SCHEME = "absolute-browser://"
        private const val ERROR_PAGE_BACK = "absolute-browser://back-to-safety"
        private const val ERROR_PAGE_PROCEED = "absolute-browser://proceed-unsafe"
        private const val ERROR_PAGE_RELOAD = "absolute-browser://reload-failed"
    }
}
