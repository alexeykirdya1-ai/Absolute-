/*
 * Copyright 2014 A.C.R. Development
 */

package com.absolute.browser.download

import android.app.*
import android.content.*
import android.net.Uri
import android.os.Environment
import android.webkit.URLUtil
import android.widget.Toast
import com.absolute.browser.database.downloads.DownloadEntry
import com.absolute.browser.database.downloads.DownloadsRepository
import com.absolute.browser.di.DatabaseScheduler
import com.absolute.browser.di.MainScheduler
import com.absolute.browser.di.NetworkScheduler
import com.absolute.browser.log.Logger
import com.absolute.browser.preference.UserPreferences
import io.reactivex.Completable
import io.reactivex.Scheduler
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DownloadHandler @Inject constructor(
    private val downloadsRepository: DownloadsRepository,
    private val downloadManager: DownloadManager,
    @param:DatabaseScheduler private val databaseScheduler: Scheduler,
    @param:NetworkScheduler private val networkScheduler: Scheduler,
    @param:MainScheduler private val mainScheduler: Scheduler,
    private val logger: Logger
) {

    fun onDownloadStart(
        context: Activity, manager: UserPreferences, url: String, userAgent: String,
        contentDisposition: String?, mimeType: String?, contentSize: String
    ) {
        logger.log(TAG, "DOWNLOAD: Trying to download from URL: $url")
        onDownloadStartNoStream(context, manager, url, userAgent, contentDisposition, mimeType, contentSize)
    }

    fun onDownloadStartNoStream(
        context: Activity, manager: UserPreferences, url: String, userAgent: String,
        contentDisposition: String?, mimeType: String?, contentSize: String
    ) {
        logger.log(TAG, "DOWNLOAD: Trying to download from URL: $url")
        Completable.fromAction {
            try {
                val downloadsDirectory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!downloadsDirectory.exists()) {
                    downloadsDirectory.mkdirs()
                }
                val requestedName = getFileNameFromURL(url, contentDisposition, mimeType)
                val filename = uniqueFileName(downloadsDirectory, requestedName)
                val destination = File(downloadsDirectory, filename)

                val request = DownloadManager.Request(Uri.parse(url))
                    .setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI or DownloadManager.Request.NETWORK_MOBILE)
                    .setAllowedOverRoaming(false)
                    .setTitle(filename)
                    .setDescription(contentSize)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)

                if (!mimeType.isNullOrBlank()) {
                    try {
                        request.setMimeType(mimeType)
                    } catch (e: Exception) {
                    }
                }

                downloadManager.enqueue(request)

                try {
                    downloadsRepository.addDownloadIfNotExists(
                        DownloadEntry(
                            url = url,
                            title = filename,
                            contentSize = contentSize,
                            timestamp = System.currentTimeMillis(),
                            mimeType = mimeType ?: "",
                            filePath = destination.absolutePath
                        )
                    ).blockingGet()
                } catch (dbEx: Exception) {
                    logger.log(TAG, "DOWNLOAD: Failed to save download entry: ${dbEx.message}")
                }

                context.runOnUiThread {
                    if (context is com.absolute.browser.browser.activity.BrowserActivity) {
                        context.showDownloadBanner(filename)
                    } else {
                        Toast.makeText(context, "Загрузка началась: $filename", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                logger.log(TAG, "DOWNLOAD: Unable to enqueue download: ${e.message}")
                context.runOnUiThread {
                    Toast.makeText(context, "Не удалось начать загрузку: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
            .subscribeOn(databaseScheduler)
            .subscribe({}, { throwable ->
                logger.log(TAG, "DOWNLOAD error: ${throwable.message}")
            })
    }

    /**
     * Records a download that was already written to disk, so it appears in the downloads screen.
     */
    fun recordDownload(url: String, fileName: String, contentSize: String, mimeType: String, filePath: String) {
        Completable.fromAction {
            try {
                downloadsRepository.addDownloadIfNotExists(
                    DownloadEntry(
                        url = url,
                        title = fileName,
                        contentSize = contentSize,
                        timestamp = System.currentTimeMillis(),
                        mimeType = mimeType,
                        filePath = filePath
                    )
                ).blockingGet()
            } catch (e: Exception) {
            }
        }
            .subscribeOn(databaseScheduler)
            .subscribe({}, {})
    }

    /**
     * Returns a file name which does not collide with a file that already exists in [directory].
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
        private const val TAG = "DownloadHandler"

        fun getFileNameFromURL(url: String?, contentDisposition: String?, mimeType: String?): String {
            return try {
                var fileName: String? = null
                if (!contentDisposition.isNullOrBlank() && contentDisposition.contains("filename=", ignoreCase = true)) {
                    fileName = ContentDispositionFileNameParser.parse(contentDisposition)
                    if (!fileName.isNullOrBlank()) {
                        try {
                            fileName = URLDecoder.decode(fileName, StandardCharsets.ISO_8859_1.toString())
                        } catch (e: Exception) {
                        }
                    }
                }
                if (fileName.isNullOrBlank() && !url.isNullOrBlank()) {
                    try {
                        val path = Uri.parse(url).path
                        if (!path.isNullOrBlank() && path.contains("/")) {
                            val segment = path.substring(path.lastIndexOf('/') + 1)
                            if (segment.isNotBlank() && segment.contains(".")) {
                                fileName = segment
                            }
                        }
                    } catch (e: Exception) {
                    }
                }
                if (fileName.isNullOrBlank()) {
                    fileName = URLUtil.guessFileName(url ?: "", contentDisposition, mimeType)
                }
                if (fileName.isNullOrBlank()) {
                    fileName = "download"
                }
                fileName
            } catch (e: Exception) {
                "download"
            }
        }
    }
}
