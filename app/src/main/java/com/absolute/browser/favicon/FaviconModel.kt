package com.absolute.browser.favicon

import com.absolute.browser.R
import com.absolute.browser.extensions.pad
import com.absolute.browser.extensions.safeUse
import com.absolute.browser.log.Logger
import com.absolute.browser.utils.DrawableUtils
import com.absolute.browser.utils.FileUtils
import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.annotation.ColorInt
import androidx.annotation.WorkerThread
import androidx.core.net.toUri
import io.reactivex.Completable
import io.reactivex.Maybe
import io.reactivex.Single
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reactive model that can fetch favicons
 * from URLs and also cache them.
 */
@Singleton
class FaviconModel @Inject constructor(
    private val application: Application,
    private val logger: Logger
) {

    private val loaderOptions = BitmapFactory.Options()
    private val bookmarkIconSize = application.resources.getDimensionPixelSize(R.dimen.material_grid_small_icon)
    private val faviconCache = object : LruCache<String, Bitmap>(FileUtils.megabytesToBytes(1).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /**
     * Dedicated client for the small icon requests. Short timeouts keep the tab switcher from
     * waiting on sites that do not answer quickly.
     */
    private val iconClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    /**
     * Retrieves a favicon from the memory cache.Bitmap may not be present if no bitmap has been
     * added for the URL or if it has been evicted from the memory cache.
     *
     * @param url the URL to retrieve the bitmap for.
     * @return the bitmap associated with the URL, may be null.
     */
    private fun getFaviconFromMemCache(url: String): Bitmap? {
        synchronized(faviconCache) {
            return faviconCache.get(url)
        }
    }

    fun createDefaultBitmapForTitle(title: String?): Bitmap {
        val firstTitleCharacter = title?.takeIf(String::isNotBlank)?.let { it[0] } ?: '?'

        @ColorInt val defaultFaviconColor = DrawableUtils.characterToColorHash(firstTitleCharacter, application)

        return DrawableUtils.createRoundedLetterImage(
            firstTitleCharacter,
            bookmarkIconSize,
            bookmarkIconSize,
            defaultFaviconColor
        )
    }

    /**
     * Adds a bitmap to the memory cache for the given URL.
     *
     * @param url    the URL to map the bitmap to.
     * @param bitmap the bitmap to store.
     */
    private fun addFaviconToMemCache(url: String, bitmap: Bitmap) {
        synchronized(faviconCache) {
            faviconCache.put(url, bitmap)
        }
    }

    /**
     * Retrieves the favicon for a URL, may be from network or cache.
     *
     * @param url   The URL that we should retrieve the favicon for.
     * @param title The title for the web page.
     */
    fun faviconForUrl(url: String, title: String): Maybe<Bitmap> = Maybe.create {
        val uri = url.toUri().toValidUri()
            ?: return@create it.onSuccess(createDefaultBitmapForTitle(title).pad())

        val cachedFavicon = getFaviconFromMemCache(url)

        if (cachedFavicon != null) {
            return@create it.onSuccess(cachedFavicon.pad())
        }

        val faviconCacheFile = getFaviconCacheFile(application, uri)

        if (faviconCacheFile.exists()) {
            val storedFavicon = BitmapFactory.decodeFile(faviconCacheFile.path, loaderOptions)

            if (storedFavicon != null) {
                addFaviconToMemCache(url, storedFavicon)
                return@create it.onSuccess(storedFavicon.pad())
            }
        }

        return@create it.onSuccess(createDefaultBitmapForTitle(title).pad())
    }

    /**
     * Downloads the real site icon (the "site logo") for [url] and caches it.
     *
     * The primary source is `/favicon.ico`; when that is missing, the page is inspected for
     * declared `<link rel="icon">` targets. SVG icons are skipped because [BitmapFactory] cannot
     * decode them, so the next candidate (usually a PNG) is used instead.
     *
     * The returned [Single] emits null when no usable icon could be downloaded. It runs on the
     * caller's scheduler, so subscribe on a background thread.
     */
    fun fetchFaviconForUrl(url: String): Single<Bitmap?> = Single.fromCallable {
        val uri = url.toUri().toValidUri() ?: return@fromCallable null

        getFaviconFromMemCache(url)?.let { return@fromCallable it.pad() }

        val cacheFile = getFaviconCacheFile(application, uri)
        if (cacheFile.exists()) {
            BitmapFactory.decodeFile(cacheFile.path, loaderOptions)?.let { stored ->
                addFaviconToMemCache(url, stored)
                return@fromCallable stored.pad()
            }
        }

        val origin = "${uri.scheme}://${uri.host}"
        val candidates = LinkedHashSet<String>()
        candidates.add("$origin/favicon.ico")

        // The declared icons are usually larger and of a better quality than /favicon.ico.
        fetchText(origin)?.let { html -> candidates.addAll(parseIconUrls(html, origin)) }
        candidates.add("$origin/apple-touch-icon.png")

        for (candidate in candidates) {
            if (candidate.endsWith(".svg", ignoreCase = true)) continue
            val bitmap = downloadBitmap(candidate) ?: continue
            addFaviconToMemCache(url, bitmap)
            cacheFaviconForUrl(bitmap, url).subscribeOn(io.reactivex.schedulers.Schedulers.io()).subscribe()
            return@fromCallable bitmap.pad()
        }

        null
    }

    private fun fetchText(url: String): String? = try {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        iconClient.newCall(request).execute().use { response ->
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                null
            } else {
                val buffer = okio.Buffer()
                body.source().read(buffer, MAX_HTML_BYTES.toLong())
                buffer.readUtf8()
            }
        }
    } catch (e: Exception) {
        null
    }

    private fun downloadBitmap(url: String): Bitmap? = try {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        iconClient.newCall(request).execute().use { response ->
            val body = response.body()
            if (!response.isSuccessful || body == null || body.contentLength() > MAX_ICON_BYTES) {
                null
            } else {
                val bytes = body.bytes()
                if (bytes.size > MAX_ICON_BYTES) null else decodeIcon(bytes)
            }
        }
    } catch (e: Exception) {
        null
    }

    /**
     * Decodes an icon and downsamples oversized images so a big touch icon does not waste memory.
     */
    private fun decodeIcon(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null
        }
        var sampleSize = 1
        while (bounds.outWidth / sampleSize > MAX_ICON_SIZE ||
            bounds.outHeight / sampleSize > MAX_ICON_SIZE
        ) {
            sampleSize *= 2
        }
        return BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sampleSize }
        )
    }

    private fun parseIconUrls(html: String, baseUrl: String): List<String> {
        val base = try {
            java.net.URI(baseUrl)
        } catch (e: Exception) {
            return emptyList()
        }
        val linkTags = LINK_TAG_REGEX.findAll(html)
        val result = mutableListOf<String>()
        for (tagMatch in linkTags) {
            val tag = tagMatch.value
            val rel = REL_REGEX.find(tag)?.groupValues?.get(1)?.lowercase() ?: continue
            if (!rel.contains("icon")) continue
            val href = HREF_REGEX.find(tag)?.groupValues?.get(1) ?: continue
            val resolved = try {
                base.resolve(href).toString()
            } catch (e: Exception) {
                null
            } ?: continue
            if (!result.contains(resolved)) {
                result.add(resolved)
            }
        }
        return result
    }

    /**
     * Caches a favicon for a particular URL.
     *
     * @param favicon the favicon to cache.
     * @param url     the URL to cache the favicon for.
     * @return an observable that notifies the consumer when it is complete.
     */
    fun cacheFaviconForUrl(favicon: Bitmap, url: String): Completable = Completable.create { emitter ->
        val uri = url.toUri().toValidUri() ?: return@create emitter.onComplete()

        logger.log(TAG, "Caching icon for ${uri.host}")
        FileOutputStream(getFaviconCacheFile(application, uri)).safeUse {
            favicon.compress(Bitmap.CompressFormat.PNG, 100, it)
            it.flush()
            emitter.onComplete()
        }
    }

    companion object {

        private const val TAG = "FaviconModel"

        private const val USER_AGENT =
            "Mozilla/5.0 (Android 13; Mobile; rv:131.0) Gecko/131.0 Firefox/131.0"
        private const val MAX_HTML_BYTES = 256 * 1024
        private const val MAX_ICON_BYTES = 512 * 1024
        private const val MAX_ICON_SIZE = 128

        private val LINK_TAG_REGEX = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
        private val REL_REGEX = Regex("rel\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
        private val HREF_REGEX = Regex("href\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)

        /**
         * Creates the cache file for the favicon image. File name will be in the form of "hash of URI host".png
         *
         * @param app the context needed to retrieve the cache directory.
         * @param validUri the URI to use as a unique identifier.
         * @return a valid cache file.
         */
        @WorkerThread
        fun getFaviconCacheFile(app: Application, validUri: ValidUri): File {
            val hash = validUri.host.hashCode().toString()

            return File(app.cacheDir, "$hash.png")
        }
    }

}
