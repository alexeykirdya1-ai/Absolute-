/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package com.absolute.browser.security

import android.net.Uri
import com.absolute.browser.ssl.SslState
import com.absolute.browser.utils.isSpecialUrl

/**
 * Helpers that decide whether the page currently shown in a tab is protected.
 *
 * The lock in the search bar is driven by this class, so the rules live in one place instead of
 * being duplicated by the activity and the dialogs.
 */
object SiteSecurity {

    private val INTERNAL_SCHEMES = setOf(
        "about", "file", "data", "javascript", "content", "resource",
        "chrome", "moz-extension", "blob", "view-source"
    )

    /**
     * Returns the host of [url] in a normalized form, or an empty string when it has no host.
     */
    fun hostOf(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return try {
            Uri.parse(url).host.orEmpty().lowercase()
        } catch (e: Exception) {
            ""
        }
    }

    /**
     * Returns `scheme://host[:port]` for [url]. Default ports are omitted so that the value can be
     * compared with the origin reported by GeckoView.
     */
    fun originOf(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return try {
            val uri = Uri.parse(url)
            val scheme = uri.scheme?.lowercase() ?: return null
            val host = uri.host?.lowercase() ?: return null
            val port = uri.port
            val defaultPort = when (scheme) {
                "http" -> 80
                "https" -> 443
                else -> -1
            }
            if (port == -1 || port == defaultPort) "$scheme://$host" else "$scheme://$host:$port"
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Internal pages (home, bookmarks, history, error pages...) have no meaningful security state.
     */
    fun isInternal(url: String?): Boolean {
        if (url.isNullOrBlank()) return true
        if (url.isSpecialUrl()) return true
        val scheme = try {
            Uri.parse(url).scheme?.lowercase()
        } catch (e: Exception) {
            null
        } ?: return true
        return scheme in INTERNAL_SCHEMES
    }

    fun isHttp(url: String?): Boolean = url != null && schemeOf(url) == "http"

    fun isHttps(url: String?): Boolean = url != null && schemeOf(url) == "https"

    /**
     * True when the connection should be treated as unprotected: plain HTTP, a certificate that
     * was rejected, or an HTTPS page that loaded insecure elements.
     */
    fun isInsecure(
        url: String?,
        sslState: SslState,
        mixedContent: Boolean = false,
        certificateError: Boolean = false,
        dangerousSite: Boolean = false
    ): Boolean {
        if (url.isNullOrBlank() || isInternal(url)) return false
        if (dangerousSite) return true
        return when (schemeOf(url)) {
            "http" -> true
            "https" -> certificateError || mixedContent || sslState is SslState.Invalid
            else -> false
        }
    }

    /**
     * True when the page is loaded over a fully valid HTTPS connection. [sslState] must already be
     * the state that belongs to [url] (the caller checks the origin).
     */
    fun isSecure(
        url: String?,
        sslState: SslState,
        mixedContent: Boolean = false,
        certificateError: Boolean = false,
        dangerousSite: Boolean = false
    ): Boolean {
        if (url.isNullOrBlank() || isInternal(url)) return false
        return schemeOf(url) == "https" &&
                sslState is SslState.Valid &&
                !mixedContent &&
                !certificateError &&
                !dangerousSite
    }

    /**
     * Upgrades a plain HTTP URL to HTTPS. Other URLs are returned unchanged.
     */
    fun upgradeToHttps(url: String): String =
        if (url.startsWith("http://", ignoreCase = true)) "https://" + url.substring(7) else url

    /**
     * Turns an HTTPS URL back into its HTTP form. Used when HTTPS-Only mode has to fall back for a
     * site that does not support HTTPS.
     */
    fun downgradeToHttp(url: String): String =
        if (url.startsWith("https://", ignoreCase = true)) "http://" + url.substring(8) else url

    private fun schemeOf(url: String): String? = try {
        Uri.parse(url).scheme?.lowercase()
    } catch (e: Exception) {
        null
    }
}
