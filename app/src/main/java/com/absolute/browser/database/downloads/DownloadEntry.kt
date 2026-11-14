package com.absolute.browser.database.downloads

/**
 * An entry in the downloads database.
 *
 * @param url The URL of the original download.
 * @param title The file name.
 * @param contentSize The user readable content size.
 * @param timestamp The time the download was started, in milliseconds since epoch.
 * @param mimeType The MIME type of the downloaded file.
 * @param filePath The absolute path of the downloaded file, when known.
 */
data class DownloadEntry(
    val url: String,
    val title: String,
    val contentSize: String,
    val timestamp: Long = 0L,
    val mimeType: String = "",
    val filePath: String = ""
)
