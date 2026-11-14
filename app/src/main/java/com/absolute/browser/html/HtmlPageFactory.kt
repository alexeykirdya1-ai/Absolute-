package com.absolute.browser.html

import android.content.Context
import android.util.Base64
import io.reactivex.Single

/**
 * A factory that builds an HTML page.
 */
interface HtmlPageFactory {

    /**
     * Build the HTML page and emit the URL.
     */
    fun buildPage(): Single<String>

}

/**
 * Converts a URL pointing at an application asset into an inline `data:` URI.
 *
 * GeckoView does not expose the app assets through `file:///android_asset`, so images referenced by
 * the generated pages have to be embedded directly into the HTML.
 */
internal fun Context.assetIconDataUri(iconUrl: String): String {
    val resourcePrefix = "resource://android/assets/"
    val legacyPrefix = "file:///android_asset/"
    val name = when {
        iconUrl.startsWith(resourcePrefix) -> iconUrl.removePrefix(resourcePrefix)
        iconUrl.startsWith(legacyPrefix) -> iconUrl.removePrefix(legacyPrefix)
        else -> return iconUrl
    }

    return try {
        val bytes = assets.open(name).readBytes()
        val mimeType = when {
            name.endsWith(".webp", ignoreCase = true) -> "image/webp"
            name.endsWith(".png", ignoreCase = true) -> "image/png"
            name.endsWith(".jpg", ignoreCase = true) ||
                    name.endsWith(".jpeg", ignoreCase = true) -> "image/jpeg"
            name.endsWith(".svg", ignoreCase = true) -> "image/svg+xml"
            name.endsWith(".gif", ignoreCase = true) -> "image/gif"
            else -> "application/octet-stream"
        }
        "data:$mimeType;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    } catch (e: Exception) {
        iconUrl
    }
}
