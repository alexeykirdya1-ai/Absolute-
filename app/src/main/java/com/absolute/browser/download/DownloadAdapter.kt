package com.absolute.browser.download

import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.absolute.browser.R
import com.absolute.browser.database.downloads.DownloadEntry
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Represents an active ongoing download task.
 */
data class ActiveDownloadTask(
    val taskId: String,
    val title: String,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long,
    val isPaused: Boolean,
    val status: Int
)

/**
 * A downloaded file resolved to a local file (when it still exists).
 */
data class DownloadFileItem(
    val entry: DownloadEntry,
    val file: File?,
    val timestamp: Long,
    val mimeType: String
) {
    val isImage: Boolean
        get() = mimeType.startsWith("image/")
}

/**
 * Adapter for the Chrome-style downloads screen. Supports active downloads, file rows, and image thumbnails.
 */
class DownloadAdapter(
    private val context: Context,
    private val onOpen: (DownloadFileItem) -> Unit,
    private val onMenu: (View, DownloadFileItem) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var allItems: List<DownloadFileItem> = emptyList()
    private var activeTasks: List<ActiveDownloadTask> = emptyList()
    private var rows: List<DownloadRow> = emptyList()
    private var query: String = ""
    private val dateFormat = SimpleDateFormat("d MMM yyyy 'г.'", Locale("ru"))

    fun submit(items: List<DownloadFileItem>, active: List<ActiveDownloadTask> = emptyList()) {
        allItems = items
        activeTasks = active
        rebuildRows()
    }

    fun setFilter(filter: String) {
        query = filter.trim()
        rebuildRows()
    }

    fun getSpanSize(position: Int): Int =
        if (getItemViewType(position) == TYPE_IMAGE) 1 else 2

    fun isEmpty(): Boolean = rows.isEmpty()

    fun itemAt(position: Int): DownloadFileItem? = when (val row = rows.getOrNull(position)) {
        is DownloadRow.FileRow -> row.item
        is DownloadRow.ImageRow -> row.item
        else -> null
    }

    private fun rebuildRows() {
        val newRows = mutableListOf<DownloadRow>()

        // Add Active Downloads at the top
        if (activeTasks.isNotEmpty()) {
            activeTasks.forEach { newRows.add(DownloadRow.ActiveRow(it)) }
        }

        val filtered = if (query.isEmpty()) {
            allItems
        } else {
            allItems.filter {
                it.entry.title.lowercase().contains(query.lowercase()) ||
                    hostOf(it.entry.url).lowercase().contains(query.lowercase())
            }
        }

        val groups = LinkedHashMap<String, MutableList<DownloadFileItem>>()
        filtered.sortedByDescending { it.timestamp }.forEach { item ->
            groups.getOrPut(dateLabel(item.timestamp)) { mutableListOf() }.add(item)
        }

        groups.entries.forEach { entry ->
            newRows.add(DownloadRow.Header(entry.key))
            entry.value.filterNot { it.isImage }.forEach { newRows.add(DownloadRow.FileRow(it)) }
            entry.value.filter { it.isImage }.forEach { newRows.add(DownloadRow.ImageRow(it)) }
        }
        rows = newRows
        notifyDataSetChanged()
    }

    private fun dateLabel(timestamp: Long): String {
        return try {
            dateFormat.format(Date(timestamp))
        } catch (e: Exception) {
            "Загрузки"
        }
    }

    private fun hostOf(url: String): String = try {
        Uri.parse(url).host?.removePrefix("www.") ?: ""
    } catch (e: Exception) {
        ""
    }

    override fun getItemViewType(position: Int): Int = when (rows.getOrNull(position)) {
        is DownloadRow.Header -> TYPE_HEADER
        is DownloadRow.ActiveRow -> TYPE_ACTIVE
        is DownloadRow.ImageRow -> TYPE_IMAGE
        else -> TYPE_FILE
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderViewHolder(
                inflater.inflate(R.layout.item_download_header, parent, false)
            )
            TYPE_ACTIVE -> ActiveViewHolder(
                inflater.inflate(R.layout.item_download_active, parent, false)
            )
            TYPE_IMAGE -> ImageViewHolder(
                inflater.inflate(R.layout.item_download_image, parent, false)
            )
            else -> FileViewHolder(
                inflater.inflate(R.layout.item_download_file, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows.getOrNull(position)) {
            is DownloadRow.Header -> (holder as HeaderViewHolder).text.text = row.label
            is DownloadRow.ActiveRow -> (holder as ActiveViewHolder).bind(row.task)
            is DownloadRow.FileRow -> (holder as FileViewHolder).bind(row.item)
            is DownloadRow.ImageRow -> (holder as ImageViewHolder).bind(row.item)
            null -> Unit
        }
    }

    override fun getItemCount(): Int = rows.size

    private inner class HeaderViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val text: TextView = view.findViewById(R.id.download_date_header)
    }

    private inner class ActiveViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val name: TextView = view.findViewById(R.id.active_download_name)
        private val info: TextView = view.findViewById(R.id.active_download_size_info)
        private val progress: ProgressBar = view.findViewById(R.id.active_download_progress_circle)
        private val pauseBtn: View = view.findViewById(R.id.active_pause_button)
        private val pauseIcon: ImageView = view.findViewById(R.id.active_pause_icon)
        private val cancelBtn: View = view.findViewById(R.id.active_cancel_button)

        fun bind(task: ActiveDownloadTask) {
            name.text = task.title

            val bytesStr = if (task.totalBytes > 0) {
                "${Formatter.formatFileSize(context, task.bytesDownloaded)} из ${Formatter.formatFileSize(context, task.totalBytes)}"
            } else {
                Formatter.formatFileSize(context, task.bytesDownloaded)
            }
            val etaStr = if (task.etaSeconds > 0) "Осталось ${formatEta(task.etaSeconds)}. • " else ""

            info.text = "$etaStr$bytesStr"

            val percent = if (task.totalBytes > 0) {
                ((task.bytesDownloaded * 100) / task.totalBytes).toInt()
            } else {
                0
            }
            progress.isIndeterminate = task.totalBytes <= 0
            if (task.totalBytes > 0) {
                progress.progress = percent
            }

            if (task.isPaused) {
                pauseIcon.setImageResource(R.drawable.ic_action_play)
            } else {
                pauseIcon.setImageResource(R.drawable.ic_action_pause)
            }

            pauseBtn.setOnClickListener {
                ActiveDownloadTracker.togglePause(task.taskId)
            }

            cancelBtn.setOnClickListener {
                ActiveDownloadTracker.cancelTask(task.taskId)
            }
        }

        private fun formatEta(seconds: Long): String {
            return if (seconds < 60) {
                "$seconds сек"
            } else {
                val mins = seconds / 60
                val secs = seconds % 60
                "$mins мин $secs сек"
            }
        }
    }

    private inner class FileViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val name: TextView = view.findViewById(R.id.download_file_name)
        private val info: TextView = view.findViewById(R.id.download_file_info)
        private val more: View = view.findViewById(R.id.download_more_button)

        fun bind(item: DownloadFileItem) {
            name.text = item.entry.title
            val host = hostOf(item.entry.url)
            info.text = listOf(host, item.entry.contentSize)
                .filter { it.isNotBlank() }
                .joinToString(" ") + " •"
            itemView.setOnClickListener { onOpen(item) }
            more.setOnClickListener { onMenu(more, item) }
            itemView.setOnLongClickListener {
                onMenu(more, item)
                true
            }
        }
    }

    private inner class ImageViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val image: ImageView = view.findViewById(R.id.download_image)

        fun bind(item: DownloadFileItem) {
            image.contentDescription = item.entry.title
            val file = item.file
            if (file != null && file.exists()) {
                DownloadThumbnailLoader.load(file, image)
            } else {
                image.setImageResource(R.drawable.ic_webpage)
            }
            itemView.setOnClickListener { onOpen(item) }
            itemView.setOnLongClickListener {
                onMenu(image, item)
                true
            }
        }
    }

    private sealed class DownloadRow {
        data class Header(val label: String) : DownloadRow()
        data class ActiveRow(val task: ActiveDownloadTask) : DownloadRow()
        data class FileRow(val item: DownloadFileItem) : DownloadRow()
        data class ImageRow(val item: DownloadFileItem) : DownloadRow()
    }

    companion object {
        const val TYPE_HEADER = 0
        const val TYPE_FILE = 1
        const val TYPE_IMAGE = 2
        const val TYPE_ACTIVE = 3
    }
}
