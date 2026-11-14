package com.absolute.browser.download

import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

data class ActiveTaskState(
    val id: String,
    val fileName: String,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long,
    val startTime: Long,
    @Volatile var isPaused: Boolean = false,
    @Volatile var isCancelled: Boolean = false,
    val isFinished: Boolean = false,
    val isFailed: Boolean = false
)

object ActiveDownloadTracker {

    private val tasks = ConcurrentHashMap<String, ActiveTaskState>()
    private val listeners = mutableSetOf<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        synchronized(listeners) { listeners.add(listener) }
    }

    fun removeListener(listener: () -> Unit) {
        synchronized(listeners) { listeners.remove(listener) }
    }

    private fun notifyListeners() {
        synchronized(listeners) {
            listeners.forEach {
                try {
                    it.invoke()
                } catch (e: Exception) {
                }
            }
        }
    }

    fun startTask(id: String, fileName: String, totalBytes: Long) {
        tasks[id] = ActiveTaskState(
            id = id,
            fileName = fileName,
            bytesDownloaded = 0L,
            totalBytes = totalBytes,
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            startTime = System.currentTimeMillis()
        )
        notifyListeners()
    }

    fun togglePause(id: String) {
        val current = tasks[id] ?: return
        current.isPaused = !current.isPaused
        notifyListeners()
    }

    fun cancelTask(id: String) {
        val current = tasks[id] ?: return
        current.isCancelled = true
        tasks.remove(id)
        notifyListeners()
    }

    fun updateProgress(id: String, bytesDownloaded: Long, totalBytes: Long) {
        val current = tasks[id] ?: return
        val now = System.currentTimeMillis()
        val elapsedSec = (now - current.startTime) / 1000.0
        var speed = 0L
        var eta = 0L

        if (elapsedSec > 0) {
            speed = (bytesDownloaded / elapsedSec).toLong().coerceAtLeast(0L)
            val effectiveTotal = if (totalBytes > 0) totalBytes else current.totalBytes
            if (speed > 0 && effectiveTotal > bytesDownloaded) {
                eta = (effectiveTotal - bytesDownloaded) / speed
            }
        }

        tasks[id] = current.copy(
            bytesDownloaded = bytesDownloaded,
            totalBytes = if (totalBytes > 0) totalBytes else current.totalBytes,
            speedBytesPerSec = speed,
            etaSeconds = eta
        )
        notifyListeners()
    }

    fun finishTask(id: String, success: Boolean) {
        val current = tasks[id] ?: return
        if (success) {
            tasks.remove(id)
        } else {
            tasks[id] = current.copy(isFinished = true, isFailed = true)
        }
        notifyListeners()
    }

    fun getTask(id: String): ActiveTaskState? = tasks[id]

    fun getActiveTasks(): List<ActiveTaskState> {
        return tasks.values.filter { !it.isFinished && !it.isCancelled }.toList()
    }
}

/**
 * Copies bytes from this InputStream to an OutputStream while reporting progress to ActiveDownloadTracker,
 * and handling pause/cancel requests.
 */
fun InputStream.copyToWithProgress(
    output: OutputStream,
    id: String,
    totalBytes: Long,
    bufferSize: Int = 8192
): Long {
    var bytesCopied: Long = 0
    val buffer = ByteArray(bufferSize)
    var bytes = read(buffer)
    var lastUpdate = System.currentTimeMillis()

    while (bytes >= 0) {
        val task = ActiveDownloadTracker.getTask(id)
        if (task?.isCancelled == true) {
            throw java.io.InterruptedIOException("Download cancelled by user")
        }

        while (task?.isPaused == true) {
            Thread.sleep(300)
            if (ActiveDownloadTracker.getTask(id)?.isCancelled == true) {
                throw java.io.InterruptedIOException("Download cancelled by user")
            }
        }

        output.write(buffer, 0, bytes)
        bytesCopied += bytes

        val now = System.currentTimeMillis()
        if (now - lastUpdate >= 250) {
            ActiveDownloadTracker.updateProgress(id, bytesCopied, totalBytes)
            lastUpdate = now
        }

        bytes = read(buffer)
    }
    ActiveDownloadTracker.updateProgress(id, bytesCopied, totalBytes)
    return bytesCopied
}
