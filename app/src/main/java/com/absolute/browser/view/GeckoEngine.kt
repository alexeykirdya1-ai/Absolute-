package com.absolute.browser.view

import android.content.Context
import com.absolute.browser.BuildConfig
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

/**
 * Holds the process wide [GeckoRuntime] and creates sessions for tabs.
 *
 * The runtime is expensive to create, so it is shared by every tab of the application.
 */
object GeckoEngine {

    @Volatile
    private var runtimeInstance: GeckoRuntime? = null

    fun runtime(context: Context): GeckoRuntime {
        runtimeInstance?.let { return it }
        synchronized(this) {
            runtimeInstance?.let { return it }
            return createRuntime(context.applicationContext).also { runtimeInstance = it }
        }
    }

    private fun createRuntime(context: Context): GeckoRuntime {
        val contentBlocking = ContentBlocking.Settings.Builder()
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.DEFAULT)
            // Chrome-parity protection against malware, unwanted software, harmful sites and
            // phishing. GeckoView uses the same Google Safe Browsing lists.
            .safeBrowsing(ContentBlocking.SafeBrowsing.DEFAULT)
            .safeBrowsingProviders(
                ContentBlocking.GOOGLE_SAFE_BROWSING_PROVIDER,
                ContentBlocking.GOOGLE_LEGACY_SAFE_BROWSING_PROVIDER
            )
            .build()

        val settings = GeckoRuntimeSettings.Builder()
            .javaScriptEnabled(true)
            .webFontsEnabled(true)
            .remoteDebuggingEnabled(BuildConfig.DEBUG)
            .aboutConfigEnabled(false)
            .loginAutofillEnabled(false)
            .automaticFontSizeAdjustment(true)
            .contentBlocking(contentBlocking)
            .build()

        return GeckoRuntime.create(context, settings).also { runtime ->
            configureExtensions(runtime)
        }
    }

    /**
     * Prepares Firefox extension support. The prompt delegate accepts extensions the user has
     * explicitly chosen to install, so installing a local `.xpi` does not get stuck on a prompt
     * that cannot be rendered by the browser UI.
     */
    private fun configureExtensions(runtime: GeckoRuntime) {
        val controller = runtime.webExtensionController
        // Required for manifest v3 extensions, which run in their own process.
        controller.enableExtensionProcessSpawning()
        controller.promptDelegate = object : WebExtensionController.PromptDelegate {
            override fun onInstallPrompt(extension: WebExtension): GeckoResult<AllowOrDeny> =
                GeckoResult.fromValue(AllowOrDeny.ALLOW)

            override fun onInstallPrompt(
                extension: WebExtension,
                permissions: Array<String>,
                origins: Array<String>
            ): GeckoResult<AllowOrDeny> = GeckoResult.fromValue(AllowOrDeny.ALLOW)

            override fun onUpdatePrompt(
                currentlyInstalled: WebExtension,
                updatedExtension: WebExtension,
                newPermissions: Array<String>,
                newOrigins: Array<String>
            ): GeckoResult<AllowOrDeny> = GeckoResult.fromValue(AllowOrDeny.ALLOW)

            override fun onOptionalPrompt(
                extension: WebExtension,
                permissions: Array<String>,
                origins: Array<String>
            ): GeckoResult<AllowOrDeny> = GeckoResult.fromValue(AllowOrDeny.ALLOW)
        }
    }

    /** The controller used to install, list and remove Firefox extensions. */
    fun extensionController(context: Context): WebExtensionController =
        runtime(context).webExtensionController

    /**
     * Creates a new [GeckoSession] that is ready to be attached to a [org.mozilla.geckoview.GeckoView].
     */
    fun newSession(context: Context, privateMode: Boolean): GeckoSession {
        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(privateMode)
            .useTrackingProtection(true)
            .suspendMediaWhenInactive(true)
            .build()
        return GeckoSession(settings).apply { open(runtime(context)) }
    }

    fun clearData(context: Context, flags: Long) {
        runtime(context).storageController.clearData(flags)
    }

    val allCaches: Long
        get() = StorageController.ClearFlags.ALL_CACHES
}
