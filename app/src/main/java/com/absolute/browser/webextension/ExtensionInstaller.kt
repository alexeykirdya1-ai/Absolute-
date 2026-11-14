package com.absolute.browser.webextension

import android.app.Activity
import android.net.Uri
import android.widget.Toast
import com.absolute.browser.R
import com.absolute.browser.view.GeckoEngine
import io.reactivex.Completable
import io.reactivex.schedulers.Schedulers
import org.mozilla.geckoview.WebExtensionController
import org.mozilla.geckoview.WebResponse
import java.io.File

/**
 * Installs Firefox extensions that the user downloads while browsing (for example from
 * addons.mozilla.org) without sending the `.xpi` through the regular download flow.
 */
object ExtensionInstaller {

    /**
     * True when the response is an extension package rather than a normal file.
     */
    fun isExtensionDownload(uri: String, mimeType: String, fileName: String): Boolean {
        val lowerMime = mimeType.lowercase()
        val lowerName = fileName.lowercase()
        return lowerMime == "application/x-xpinstall" ||
            lowerName.endsWith(".xpi") ||
            (uri.contains("addons.mozilla.org", ignoreCase = true) &&
                lowerMime == "application/octet-stream")
    }

    /**
     * Reads the response body into app storage and hands the file to GeckoView. Runs off the main
     * thread because add-on packages are usually a few megabytes.
     */
    fun installFromResponse(activity: Activity, response: WebResponse) {
        val body = response.body
        if (body == null) {
            Toast.makeText(activity, R.string.extension_install_failed, Toast.LENGTH_LONG).show()
            return
        }

        val directory = File(activity.cacheDir, "extensions").apply { mkdirs() }
        val file = File(directory, "download_${System.currentTimeMillis()}.xpi")

        Toast.makeText(activity, R.string.extension_installing, Toast.LENGTH_SHORT).show()

        Completable.fromAction {
            body.use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
        }
            .subscribeOn(Schedulers.io())
            .subscribe({
                activity.runOnUiThread { installFile(activity, file) }
            }, {
                file.delete()
                activity.runOnUiThread {
                    Toast.makeText(activity, R.string.extension_install_failed, Toast.LENGTH_LONG).show()
                }
            })
    }

    private fun installFile(activity: Activity, file: File) {
        GeckoEngine.extensionController(activity)
            .install(
                Uri.fromFile(file).toString(),
                WebExtensionController.INSTALLATION_METHOD_FROM_FILE
            )
            .accept({
                file.delete()
                activity.runOnUiThread {
                    Toast.makeText(activity, R.string.extension_installed, Toast.LENGTH_LONG).show()
                }
            }, { error ->
                file.delete()
                activity.runOnUiThread {
                    Toast.makeText(
                        activity,
                        error?.message ?: activity.getString(R.string.extension_install_failed),
                        Toast.LENGTH_LONG
                    ).show()
                }
            })
    }
}
