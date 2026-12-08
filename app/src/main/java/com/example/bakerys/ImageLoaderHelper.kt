package com.example.bakerys

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import android.util.Log
import android.util.LruCache
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Collections
import java.util.WeakHashMap

/**
 * Helper terpusat untuk memuat gambar dari:
 * - Data URI Base64 (`data:image/...;base64,...`)
 * - URL HTTP/HTTPS (Supabase Storage atau URL publik) dengan cache memori + disk
 * - File lokal (`file://...`) dengan validasi keberadaan file
 * - URI Content Provider (`content://...`) dengan proteksi SecurityException
 * - Fallback drawable resource agar ImageView tidak pernah kosong atau menampilkan sisa ViewHolder ter-recycle
 */
object ImageLoaderHelper {

    private val maxMemoryKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
    private val cacheSizeKb = (maxMemoryKb / 8).coerceIn(4 * 1024, 24 * 1024)

    private val memoryCache = object : LruCache<String, Bitmap>(cacheSizeKb) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return (value.byteCount / 1024).coerceAtLeast(1)
        }
    }

    private val viewTargets: MutableMap<ImageView, String> =
        Collections.synchronizedMap(WeakHashMap())

    private val scope = CoroutineScope(Dispatchers.Main)

    fun loadImage(
        imageView: ImageView?,
        source: String?,
        fallbackResId: Int,
        localUri: Uri? = null
    ) {
        if (imageView == null) return
        val effectiveSource = source?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
            ?: localUri?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

        val targetKey = effectiveSource ?: "res:$fallbackResId"
        viewTargets[imageView] = targetKey

        fun applyFallback() {
            if (fallbackResId != 0) {
                imageView.setImageResource(fallbackResId)
            } else {
                imageView.setImageDrawable(null)
            }
        }

        if (effectiveSource == null) {
            applyFallback()
            return
        }

        // 1. Cek cache memori terlebih dahulu (instan, tanpa kedipan)
        val cached = memoryCache.get(targetKey)
        if (cached != null && !cached.isRecycled) {
            imageView.setImageBitmap(cached)
            return
        }

        when {
            // 2. Base64 Data URI (`data:image/...;base64,...`)
            effectiveSource.startsWith("data:image", ignoreCase = true) -> {
                applyFallback()
                scope.launch {
                    val bmp = withContext(Dispatchers.IO) {
                        decodeDataUri(effectiveSource)?.also { memoryCache.put(targetKey, it) }
                    }
                    if (viewTargets[imageView] == targetKey) {
                        if (bmp != null) {
                            imageView.setImageBitmap(bmp)
                        } else {
                            applyFallback()
                        }
                    }
                }
            }

            // 3. URL Remote (`http://` atau `https://`)
            effectiveSource.startsWith("http://", ignoreCase = true) ||
                effectiveSource.startsWith("https://", ignoreCase = true) -> {
                applyFallback()
                val ctx = imageView.context.applicationContext
                scope.launch {
                    val bmp = withContext(Dispatchers.IO) {
                        loadFromNetworkOrDisk(ctx, effectiveSource)?.also {
                            memoryCache.put(targetKey, it)
                        }
                    }
                    if (viewTargets[imageView] == targetKey) {
                        if (bmp != null) {
                            imageView.setImageBitmap(bmp)
                        } else {
                            applyFallback()
                        }
                    }
                }
            }

            // 4. File lokal (`file://...` atau path absolut `/...`)
            effectiveSource.startsWith("file://", ignoreCase = true) ||
                effectiveSource.startsWith("/") -> {
                val path = if (effectiveSource.startsWith("file://", ignoreCase = true)) {
                    Uri.parse(effectiveSource).path
                } else {
                    effectiveSource
                }
                val file = if (!path.isNullOrEmpty()) File(path) else null
                if (file != null && file.exists() && file.length() > 0L) {
                    applyFallback()
                    scope.launch {
                        val bmp = withContext(Dispatchers.IO) {
                            decodeFileScaled(file)?.also { memoryCache.put(targetKey, it) }
                        }
                        if (viewTargets[imageView] == targetKey) {
                            if (bmp != null) {
                                imageView.setImageBitmap(bmp)
                            } else {
                                applyFallback()
                            }
                        }
                    }
                } else {
                    applyFallback()
                }
            }

            // 5. Content URI (`content://...`) dimuat asinkron di IO agar aman dari recycled view & SecurityException
            effectiveSource.startsWith("content://", ignoreCase = true) -> {
                applyFallback()
                val ctx = imageView.context.applicationContext
                scope.launch {
                    val bmp = withContext(Dispatchers.IO) {
                        decodeContentUriScaled(ctx, effectiveSource)?.also { memoryCache.put(targetKey, it) }
                    }
                    if (viewTargets[imageView] == targetKey) {
                        if (bmp != null) {
                            imageView.setImageBitmap(bmp)
                        } else {
                            applyFallback()
                        }
                    }
                }
            }

            // 6. Format lain
            else -> {
                applyFallback()
            }
        }
    }

    /**
     * Memuat avatar user di Moderasi User atau Profil secara aman:
     * menangani path lama `profile_image.jpg` yang sempat dipakai bersama oleh beberapa akun,
     * serta memastikan fallback avatar default tampil bila file lokal milik user lain tidak ada.
     */
    fun loadUserAvatar(
        imageView: ImageView?,
        fotoProfil: String?,
        userId: String?,
        username: String?,
        fallbackResId: Int,
        isCurrentLoggedInUser: Boolean = false
    ) {
        if (imageView == null) return
        val ctx = imageView.context
        val trimmed = fotoProfil?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

        if (trimmed != null && trimmed.endsWith("/profile_image.jpg")) {
            // Cek file khusus per-user terlebih dahulu
            if (!userId.isNullOrBlank()) {
                val perUserFile = File(ctx.filesDir, "profile_${userId}.jpg")
                if (perUserFile.exists() && perUserFile.length() > 0L) {
                    loadImage(imageView, Uri.fromFile(perUserFile).toString(), fallbackResId)
                    return
                }
            }
            // Path lama `profile_image.jpg` hanya boleh dipakai pemilik aslinya (atau user aktif yang baru menyimpan)
            val sharedFile = File(ctx.filesDir, "profile_image.jpg")
            val prefs = ctx.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
            val legacyOwnerId = prefs.getString("legacy_profile_image_owner_id", null)
            val isLegacyOwner = when {
                !legacyOwnerId.isNullOrBlank() && !userId.isNullOrBlank() -> legacyOwnerId == userId
                !username.isNullOrBlank() -> username.equals("wapa", ignoreCase = true)
                else -> isCurrentLoggedInUser
            }
            if (isLegacyOwner && sharedFile.exists() && sharedFile.length() > 0L) {
                loadImage(imageView, Uri.fromFile(sharedFile).toString(), fallbackResId)
            } else {
                viewTargets[imageView] = "res:$fallbackResId"
                imageView.setImageResource(fallbackResId)
            }
            return
        }

        loadImage(imageView, trimmed, fallbackResId)
    }

    fun invalidateKey(source: String?) {
        if (!source.isNullOrBlank()) {
            memoryCache.remove(source.trim())
        }
    }

    private fun decodeDataUri(dataUri: String): Bitmap? {
        return try {
            val commaIdx = dataUri.indexOf(',')
            if (commaIdx == -1 || commaIdx >= dataUri.length - 1) return null
            val base64Part = dataUri.substring(commaIdx + 1)
            val bytes = Base64.decode(base64Part, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: Exception) {
            Log.e("IMAGE_LOADER", "Gagal decode Base64 data URI: ${e.message}")
            null
        }
    }

    private fun decodeContentUriScaled(context: Context, uriString: String, maxDim: Int = 1080): Bitmap? {
        return try {
            val uri = Uri.parse(uriString)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                var inSample = 1
                while ((bounds.outWidth / inSample) > maxDim * 2 || (bounds.outHeight / inSample) > maxDim * 2) {
                    inSample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = inSample }
                val bmp = context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, opts)
                }
                if (bmp != null) return bmp
            }
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val maxSide = maxOf(info.size.width, info.size.height)
                if (maxSide > maxDim) {
                    val scale = maxDim.toFloat() / maxSide.toFloat()
                    decoder.setTargetSize(
                        (info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1)
                    )
                }
            }
        } catch (e: Exception) {
            Log.w("IMAGE_LOADER", "Gagal muat content URI: ${e.message}")
            null
        }
    }

    private fun decodeFileScaled(file: File, maxDim: Int = 1080): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var inSample = 1
            while ((bounds.outWidth / inSample) > maxDim * 2 || (bounds.outHeight / inSample) > maxDim * 2) {
                inSample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = inSample }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (e: Exception) {
            Log.e("IMAGE_LOADER", "Gagal decode file ${file.name}: ${e.message}")
            null
        }
    }

    private fun loadFromNetworkOrDisk(context: Context, urlString: String): Bitmap? {
        val cacheDir = File(context.cacheDir, "img_cache").apply { if (!exists()) mkdirs() }
        val cacheFile = File(cacheDir, "${sha256(urlString)}.jpg")

        if (cacheFile.exists() && cacheFile.length() > 0L) {
            decodeFileScaled(cacheFile)?.let { return it }
        }

        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlString)
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                doInput = true
            }
            if (conn.responseCode in 200..299) {
                val bytes = conn.inputStream.use { it.readBytes() }
                if (bytes.isNotEmpty()) {
                    try {
                        FileOutputStream(cacheFile).use { it.write(bytes) }
                    } catch (_: Exception) {}
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } else {
                    null
                }
            } else {
                null
            }
        } catch (e: Exception) {
            Log.w("IMAGE_LOADER", "Gagal unduh gambar $urlString: ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }
}
