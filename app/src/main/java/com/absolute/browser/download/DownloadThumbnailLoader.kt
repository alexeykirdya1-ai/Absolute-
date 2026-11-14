package com.absolute.browser.download

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.util.concurrent.Executors

/**
 * A small asynchronous loader used to render square thumbnails for downloaded images.
 */
object DownloadThumbnailLoader {

    private const val MAX_BITMAP_DIMENSION = 640

    private val executor = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>(8 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun load(file: File, imageView: ImageView) {
        val key = "${file.absolutePath}:${file.lastModified()}"
        imageView.tag = key

        cache.get(key)?.let {
            imageView.setImageBitmap(it)
            return
        }

        imageView.setImageDrawable(null)
        executor.execute {
            val bitmap = decode(file)
            if (bitmap != null) {
                cache.put(key, bitmap)
                mainHandler.post {
                    if (imageView.tag == key) {
                        imageView.setImageBitmap(bitmap)
                    }
                }
            }
        }
    }

    private fun decode(file: File): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            while (bounds.outWidth / sampleSize > MAX_BITMAP_DIMENSION ||
                bounds.outHeight / sampleSize > MAX_BITMAP_DIMENSION
            ) {
                sampleSize *= 2
            }

            val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeFile(file.absolutePath, options)
        } catch (e: Exception) {
            null
        }
    }
}
