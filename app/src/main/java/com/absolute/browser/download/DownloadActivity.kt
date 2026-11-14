/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * Created by Absolute 10/01/2020 */

package com.absolute.browser.download

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.absolute.browser.R
import com.absolute.browser.database.downloads.DownloadEntry
import com.absolute.browser.database.downloads.DownloadsRepository
import com.absolute.browser.di.injector
import com.absolute.browser.settings.activity.SettingsActivity
import io.reactivex.Single
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.CompositeDisposable
import io.reactivex.schedulers.Schedulers
import java.io.File
import javax.inject.Inject

/**
 * A native, Chrome-style downloads screen: document rows with metadata for files and square
 * thumbnails for images, grouped by active downloads and date.
 */
class DownloadActivity : AppCompatActivity() {

    @Inject
    internal lateinit var downloadsRepository: DownloadsRepository

    @Inject
    internal lateinit var downloadManager: DownloadManager

    private lateinit var downloadsList: RecyclerView
    private lateinit var emptyView: View
    private lateinit var searchContainer: View
    private lateinit var searchInput: EditText
    private lateinit var clearSearch: View

    private lateinit var adapter: DownloadAdapter
    private val disposables = CompositeDisposable()
    private var allItems: List<DownloadFileItem> = emptyList()

    private val handler = Handler(Looper.getMainLooper())
    private val previousSnapshots = HashMap<Long, Snapshot>()

    private data class Snapshot(val bytes: Long, val timestamp: Long)

    private val pollRunnable = object : Runnable {
        override fun run() {
            pollActiveDownloads()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        injector.inject(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_download_manager)

        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        downloadsList = findViewById(R.id.downloads_list)
        emptyView = findViewById(R.id.downloads_empty)
        searchContainer = findViewById(R.id.downloads_search_container)
        searchInput = findViewById(R.id.downloads_search_input)
        clearSearch = findViewById(R.id.downloads_clear_search)

        adapter = DownloadAdapter(
            context = this,
            onOpen = ::openFile,
            onMenu = ::showItemMenu
        )
        val layoutManager = GridLayoutManager(this, 2)
        layoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = adapter.getSpanSize(position)
        }
        downloadsList.layoutManager = layoutManager
        downloadsList.adapter = adapter
        downloadsList.itemAnimator = null

        findViewById<View>(R.id.downloads_close_button).setOnClickListener { finish() }
        findViewById<View>(R.id.downloads_settings_button).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<View>(R.id.downloads_search_button).setOnClickListener {
            toggleSearch()
        }
        clearSearch.setOnClickListener {
            searchInput.setText("")
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString() ?: ""
                adapter.setFilter(query)
                clearSearch.visibility = if (query.isNotEmpty()) View.VISIBLE else View.GONE
                updateEmptyState()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        loadDownloads()
    }

    private val trackerListener: () -> Unit = {
        handler.post { pollActiveDownloads() }
    }

    override fun onResume() {
        super.onResume()
        ActiveDownloadTracker.addListener(trackerListener)
        handler.post(pollRunnable)
    }

    override fun onPause() {
        ActiveDownloadTracker.removeListener(trackerListener)
        handler.removeCallbacks(pollRunnable)
        super.onPause()
    }

    private fun toggleSearch() {
        if (searchContainer.visibility == View.VISIBLE) {
            searchContainer.visibility = View.GONE
            searchInput.setText("")
            hideKeyboard()
        } else {
            searchContainer.visibility = View.VISIBLE
            searchInput.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    private fun loadDownloads() {
        disposables.add(
            downloadsRepository.getAllDownloads()
                .subscribeOn(Schedulers.io())
                .map { entries -> entries.map(::resolveItem) }
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe({ items ->
                    allItems = items
                    pollActiveDownloads()
                }, {
                    allItems = emptyList()
                    pollActiveDownloads()
                })
        )
    }

    private fun pollActiveDownloads() {
        disposables.add(
            Single.fromCallable { queryActiveDownloads() }
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe({ active ->
                    adapter.submit(allItems, active)
                    updateEmptyState()
                }, {
                    adapter.submit(allItems, emptyList())
                    updateEmptyState()
                })
        )
    }

    private fun queryActiveDownloads(): List<ActiveDownloadTask> {
        val activeList = mutableListOf<ActiveDownloadTask>()

        for (task in ActiveDownloadTracker.getActiveTasks()) {
            activeList.add(
                ActiveDownloadTask(
                    taskId = task.id,
                    title = task.fileName,
                    bytesDownloaded = task.bytesDownloaded,
                    totalBytes = task.totalBytes,
                    speedBytesPerSec = task.speedBytesPerSec,
                    etaSeconds = task.etaSeconds,
                    isPaused = task.isPaused,
                    status = 1
                )
            )
        }

        val query = DownloadManager.Query().setFilterByStatus(
            DownloadManager.STATUS_RUNNING or DownloadManager.STATUS_PENDING
        )
        try {
            downloadManager.query(query)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DownloadManager.COLUMN_ID)
                val titleIdx = cursor.getColumnIndex(DownloadManager.COLUMN_TITLE)
                val bytesIdx = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val totalIdx = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                val statusIdx = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)

                val now = System.currentTimeMillis()

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idIdx)
                    val title = cursor.getString(titleIdx) ?: "Download"
                    val bytesSoFar = cursor.getLong(bytesIdx)
                    val totalBytes = cursor.getLong(totalIdx)
                    val status = cursor.getInt(statusIdx)

                    val prevSnapshot = previousSnapshots[id]
                    var speed = 0L
                    var eta = 0L

                    if (prevSnapshot != null && now > prevSnapshot.timestamp) {
                        val timeDiffSec = (now - prevSnapshot.timestamp) / 1000.0
                        if (timeDiffSec > 0) {
                            val bytesDiff = bytesSoFar - prevSnapshot.bytes
                            speed = (bytesDiff / timeDiffSec).toLong().coerceAtLeast(0L)
                            if (speed > 0 && totalBytes > bytesSoFar) {
                                eta = (totalBytes - bytesSoFar) / speed
                            }
                        }
                    }

                    previousSnapshots[id] = Snapshot(bytesSoFar, now)

                    if (activeList.none { it.title == title }) {
                        activeList.add(
                            ActiveDownloadTask(
                                taskId = id.toString(),
                                title = title,
                                bytesDownloaded = bytesSoFar,
                                totalBytes = totalBytes,
                                speedBytesPerSec = speed,
                                etaSeconds = eta,
                                isPaused = false,
                                status = status
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
        }
        return activeList
    }

    private fun resolveItem(entry: DownloadEntry): DownloadFileItem {
        val file = resolveFile(entry)
        val timestamp = entry.timestamp.takeIf { it > 0L }
            ?: file?.lastModified()
            ?: 0L
        val mimeType = entry.mimeType.ifBlank { mimeTypeFor(entry.title) }
        return DownloadFileItem(entry, file, timestamp, mimeType)
    }

    private fun resolveFile(entry: DownloadEntry): File? {
        if (entry.filePath.isNotBlank()) {
            val file = File(entry.filePath)
            if (file.exists()) return file
        }
        val publicFile = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            entry.title
        )
        if (publicFile.exists()) return publicFile
        val privateFile = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), entry.title)
        return privateFile.takeIf { it.exists() }
    }

    private fun mimeTypeFor(fileName: String): String {
        val extension = fileName.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: ""
    }

    private fun updateEmptyState() {
        emptyView.visibility = if (adapter.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun openFile(item: DownloadFileItem) {
        val file = item.file
        if (file == null || !file.exists()) {
            Toast.makeText(this, R.string.downloads_missing, Toast.LENGTH_SHORT).show()
            return
        }
        val mime = item.mimeType.ifBlank { "*/*" }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.downloads_open_failed, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, R.string.downloads_open_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareFile(item: DownloadFileItem) {
        val file = item.file
        if (file == null || !file.exists()) {
            Toast.makeText(this, R.string.downloads_missing, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND)
                .setType(item.mimeType.ifBlank { "*/*" })
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(intent, getString(R.string.downloads_share)))
        } catch (e: Exception) {
            Toast.makeText(this, R.string.downloads_open_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showItemMenu(anchor: View, item: DownloadFileItem) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, MENU_OPEN, 0, R.string.downloads_open)
        popup.menu.add(0, MENU_SHARE, 1, R.string.downloads_share)
        popup.menu.add(0, MENU_DELETE, 2, R.string.downloads_delete)
        popup.setOnMenuItemClickListener { menuItem ->
            when (menuItem.itemId) {
                MENU_OPEN -> openFile(item)
                MENU_SHARE -> shareFile(item)
                MENU_DELETE -> deleteItem(item)
            }
            true
        }
        popup.show()
    }

    private fun deleteItem(item: DownloadFileItem) {
        val file = item.file
        if (file != null && file.exists() && file.delete()) {
            MediaScannerConnection.scanFile(this, arrayOf(file.absolutePath), null, null)
        }
        disposables.add(
            downloadsRepository.deleteDownload(item.entry.url)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe({
                    Toast.makeText(this, R.string.downloads_deleted, Toast.LENGTH_SHORT).show()
                    loadDownloads()
                }, {
                    loadDownloads()
                })
        )
    }

    override fun onDestroy() {
        disposables.clear()
        super.onDestroy()
    }

    companion object {
        private const val MENU_OPEN = 1
        private const val MENU_SHARE = 2
        private const val MENU_DELETE = 3
    }
}
