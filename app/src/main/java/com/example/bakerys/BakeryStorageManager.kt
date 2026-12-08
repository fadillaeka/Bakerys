@file:OptIn(kotlinx.serialization.InternalSerializationApi::class)
package com.example.bakerys

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import android.util.Log
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

object BakeryStorageManager {

    private const val PREFS_NAME = "bakery_app_database"
    private const val KEY_DISUKAI = "key_daftar_disukai"
    private const val KEY_TERSIMPAN = "key_daftar_tersimpan"
    private const val KEY_DRAFT = "key_daftar_draft"
    private const val KEY_POST_LIKES_LOCAL = "key_post_likes_local"

    private fun JsonObject.strOrNull(key: String): String? {
        val v = this[key]?.jsonPrimitive?.contentOrNull?.trim()
        return if (v.isNullOrEmpty() || v == "null") null else v
    }

    private fun simpanLikePostLokal(context: Context?, postId: Long, isLiked: Boolean, count: Int) {
        if (context == null) return
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_POST_LIKES_LOCAL, "{}") ?: "{}"
            val obj = JSONObject(raw)
            val itemObj = JSONObject().apply {
                put("liked", isLiked)
                put("count", count.coerceAtLeast(0))
            }
            obj.put(postId.toString(), itemObj)
            prefs.edit().putString(KEY_POST_LIKES_LOCAL, obj.toString()).apply()
        } catch (e: Exception) {
            Log.e("LOCAL_SUKA", "Gagal simpan like lokal: ${e.message}")
        }
    }

    private fun ambilLikePostLokal(context: Context?, postId: Long): Pair<Int, Boolean>? {
        if (context == null) return null
        return try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_POST_LIKES_LOCAL, null) ?: return null
            val obj = JSONObject(raw)
            if (!obj.has(postId.toString())) return null
            val itemObj = obj.getJSONObject(postId.toString())
            Pair(itemObj.optInt("count", 0), itemObj.optBoolean("liked", false))
        } catch (_: Exception) {
            null
        }
    }

    // Default UUID fallback jika auth session kosong agar foreign key database tetap valid
    private const val DEFAULT_FALLBACK_USER_ID = "5f56f432-b24a-434c-8ce1-b3669d34b303"

    /**
     * Helper kompresi gambar di background (Dispatchers.IO):
     * - Resize dimensi maksimal menjadi 1080px dengan menjaga rasio aspek
     * - Kompres ke format JPEG kualitas 75% (turunkan bertahap jika masih > 300 KB)
     */
    suspend fun kompresDanSimpanGambar(
        context: Context,
        uri: Uri,
        fileName: String,
        maxDimension: Int = 1080,
        initialQuality: Int = 75,
        maxBytes: Int = 300 * 1024
    ): Uri? = withContext(Dispatchers.IO) {
        try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }

            val srcWidth = boundsOpts.outWidth
            val srcHeight = boundsOpts.outHeight
            if (srcWidth <= 0 || srcHeight <= 0) return@withContext null

            var inSampleSize = 1
            while ((srcWidth / inSampleSize) > maxDimension * 2 || (srcHeight / inSampleSize) > maxDimension * 2) {
                inSampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { this.inSampleSize = inSampleSize }
            val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return@withContext null

            val maxSide = maxOf(decoded.width, decoded.height)
            val scaledBitmap = if (maxSide > maxDimension) {
                val scale = maxDimension.toFloat() / maxSide.toFloat()
                val targetW = (decoded.width * scale).toInt().coerceAtLeast(1)
                val targetH = (decoded.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            val baos = ByteArrayOutputStream()
            var quality = initialQuality
            scaledBitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            while (baos.size() > maxBytes && quality > 40) {
                baos.reset()
                quality -= 10
                scaledBitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            }
            scaledBitmap.recycle()

            val outFile = File(context.filesDir, fileName)
            FileOutputStream(outFile).use { fos ->
                fos.write(baos.toByteArray())
                fos.flush()
            }
            Log.d("IMAGE_COMPRESS", "Gambar dikompres: ${baos.size() / 1024} KB (quality=$quality)")
            Uri.fromFile(outFile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("IMAGE_COMPRESS", "Gagal kompres gambar: ${e.message}")
            null
        }
    }

    fun isValueTooLongError(e: Throwable): Boolean {
        val msg = e.message?.lowercase().orEmpty()
        return msg.contains("22001") || msg.contains("value too long") || msg.contains("character varying")
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(48)
    }

    private fun decodeUriBitmap(context: Context, uri: Uri, maxDimension: Int): Bitmap? {
        try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            val srcWidth = boundsOpts.outWidth
            val srcHeight = boundsOpts.outHeight
            if (srcWidth > 0 && srcHeight > 0) {
                var inSampleSize = 1
                while ((srcWidth / inSampleSize) > maxDimension * 2 || (srcHeight / inSampleSize) > maxDimension * 2) {
                    inSampleSize *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply { this.inSampleSize = inSampleSize }
                val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOpts)
                }
                if (decoded != null) return decoded
            }
        } catch (e: Exception) {
            Log.w("IMAGE_DECODE", "BitmapFactory gagal, coba ImageDecoder: ${e.message}")
        }
        return try {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val maxSide = maxOf(info.size.width, info.size.height)
                if (maxSide > maxDimension) {
                    val scale = maxDimension.toFloat() / maxSide.toFloat()
                    decoder.setTargetSize(
                        (info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1)
                    )
                }
            }
        } catch (e: Exception) {
            Log.e("IMAGE_DECODE", "ImageDecoder gagal: ${e.message}")
            null
        }
    }

    private fun kompresKeByteArray(
        context: Context,
        uri: Uri,
        maxDimension: Int,
        initialQuality: Int,
        maxBytes: Int
    ): ByteArray? {
        return try {
            val decoded = decodeUriBitmap(context, uri, maxDimension) ?: return null

            val maxSide = maxOf(decoded.width, decoded.height)
            val scaledBitmap = if (maxSide > maxDimension) {
                val scale = maxDimension.toFloat() / maxSide.toFloat()
                val targetW = (decoded.width * scale).toInt().coerceAtLeast(1)
                val targetH = (decoded.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            val baos = ByteArrayOutputStream()
            var quality = initialQuality
            scaledBitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            while (baos.size() > maxBytes && quality > 25) {
                baos.reset()
                quality -= 10
                scaledBitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            }
            scaledBitmap.recycle()
            baos.toByteArray()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("IMAGE_ENCODE", "Gagal kompres byte array: ${e.message}")
            null
        }
    }

    private fun uploadKeSupabaseStorageJikaTersedia(
        bytes: ByteArray,
        folder: String,
        fileName: String
    ): String? {
        val token = try {
            SupabaseClient.instance.auth.currentAccessTokenOrNull()
        } catch (_: Exception) {
            null
        } ?: SupabaseClient.SUPABASE_ANON_KEY

        val buckets = listOf("bakerys", "images", "resep", "avatars", "public")
        for (bucket in buckets) {
            var conn: HttpURLConnection? = null
            try {
                val objectPath = "$folder/$fileName"
                val uploadUrl = "${SupabaseClient.SUPABASE_URL}/storage/v1/object/$bucket/$objectPath"
                conn = (URL(uploadUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8_000
                    readTimeout = 12_000
                    doOutput = true
                    setRequestProperty("apikey", SupabaseClient.SUPABASE_ANON_KEY)
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "image/jpeg")
                    setRequestProperty("x-upsert", "true")
                }
                conn.outputStream.use { it.write(bytes) }
                if (conn.responseCode in 200..299) {
                    val publicUrl = "${SupabaseClient.SUPABASE_URL}/storage/v1/object/public/$bucket/$objectPath"
                    Log.d("SUPABASE_STORAGE", "Berhasil upload gambar ke bucket $bucket: $publicUrl")
                    return publicUrl
                }
            } catch (e: Exception) {
                Log.d("SUPABASE_STORAGE", "Lewati bucket $bucket: ${e.message}")
            } finally {
                conn?.disconnect()
            }
        }
        return null
    }

    /**
     * Menyiapkan gambar persisten lintas perangkat:
     * 1. Selalu simpan salinan lokal unik di filesDir (`fileName`) sebagai backup offline.
     * 2. Coba upload ke Supabase Storage (jika bucket tersedia) -> mengembalikan URL HTTPS publik.
     * 3. Jika belum ada bucket Storage, encode JPEG terkompresi sebagai Base64 data URI
     *    (`data:image/jpeg;base64,...`) agar tersimpan permanen di database Supabase.
     * Mengembalikan Pair(localUri, persistentString).
     */
    suspend fun siapkanGambarPersisten(
        context: Context,
        uri: Uri,
        folder: String,
        fileName: String,
        isAvatar: Boolean = false
    ): Pair<Uri?, String?> = withContext(Dispatchers.IO) {
        val uriStr = uri.toString().trim()
        if (uriStr.startsWith("https://", ignoreCase = true) ||
            uriStr.startsWith("http://", ignoreCase = true) ||
            uriStr.startsWith("data:image", ignoreCase = true)
        ) {
            return@withContext Pair(uri, uriStr)
        }

        val maxDim = if (isAvatar) 320 else 720
        val maxBytes = if (isAvatar) 24 * 1024 else 48 * 1024
        val bytes = kompresKeByteArray(context, uri, maxDim, 75, maxBytes)
            ?: return@withContext Pair(null, null)

        val localFile = File(context.filesDir, fileName)
        try {
            FileOutputStream(localFile).use { fos ->
                fos.write(bytes)
                fos.flush()
            }
        } catch (e: Exception) {
            Log.e("IMAGE_PERSIST", "Gagal tulis file lokal $fileName: ${e.message}")
        }
        val localUri = if (localFile.exists() && localFile.length() > 0L) Uri.fromFile(localFile) else null

        val remoteUrl = uploadKeSupabaseStorageJikaTersedia(bytes, folder, fileName)
        if (!remoteUrl.isNullOrBlank()) {
            return@withContext Pair(localUri, remoteUrl)
        }

        val base64Str = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val dataUri = "data:image/jpeg;base64,$base64Str"
        Pair(localUri, dataUri)
    }

    /**
     * Mengambil ringkasan jumlah suka & status suka user untuk daftar postingan dalam 1 query paralel
     * agar tidak terjadi N+1 / 2N query berurutan.
     */
    suspend fun ambilRingkasanSukaPostingan(
        context: Context?,
        postIds: List<Long>
    ): Map<Long, Pair<Int, Boolean>> = withContext(Dispatchers.IO) {
        if (postIds.isEmpty()) return@withContext emptyMap()
        try {
            val currentUserId = dapatkanUserId(context)
            val rows = SupabaseClient.instance.from("suka")
                .select(Columns.list("resep_id", "user_id"))
                .decodeList<JsonObject>()

            val targetSet = postIds.toHashSet()
            val userSets = HashMap<Long, MutableSet<String>>()

            for (row in rows) {
                val resepId = row["resep_id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: continue
                if (!targetSet.contains(resepId)) continue
                val uid = row.strOrNull("user_id") ?: continue
                userSets.getOrPut(resepId) { HashSet() }.add(uid)
            }

            postIds.associateWith { id ->
                val serverSet = userSets[id]
                val serverCount = serverSet?.size ?: 0
                val serverLiked = serverSet?.contains(currentUserId) == true
                val localFallback = ambilLikePostLokal(context, id)
                if (serverCount > 0 || serverLiked) {
                    Pair(serverCount, serverLiked)
                } else if (localFallback != null) {
                    localFallback
                } else {
                    Pair(0, false)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("SUPABASE_SUKA", "Gagal ambil ringkasan suka: ${e.message}")
            postIds.associateWith { id -> ambilLikePostLokal(context, id) ?: Pair(0, false) }
        }
    }

    /**
     * Mengambil jumlah like & status like user dari gabungan tabel suka dan resep_disukai (union distinct user_id).
     */
    suspend fun ambilRingkasanSukaResep(
        context: Context?,
        resepIds: List<Long>
    ): Map<Long, Pair<Int, Boolean>> = withContext(Dispatchers.IO) {
        if (resepIds.isEmpty()) return@withContext emptyMap()
        val currentUserId = dapatkanUserId(context)
        val targetSet = resepIds.toHashSet()
        val userSets = HashMap<Long, MutableSet<String>>()

        coroutineScope {
            val sukaJob = async {
                try {
                    SupabaseClient.instance.from("suka")
                        .select(Columns.list("resep_id", "user_id"))
                        .decodeList<JsonObject>()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
            }
            val disukaiJob = async {
                try {
                    SupabaseClient.instance.from("resep_disukai")
                        .select(Columns.list("resep_id", "user_id"))
                        .decodeList<JsonObject>()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
            }

            for (row in sukaJob.await()) {
                val rId = row["resep_id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: continue
                if (!targetSet.contains(rId)) continue
                val uid = row.strOrNull("user_id") ?: continue
                userSets.getOrPut(rId) { HashSet() }.add(uid)
            }
            for (row in disukaiJob.await()) {
                val rId = row["resep_id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: continue
                if (!targetSet.contains(rId)) continue
                val uid = row.strOrNull("user_id") ?: continue
                userSets.getOrPut(rId) { HashSet() }.add(uid)
            }
        }

        resepIds.associateWith { id ->
            val set = userSets[id]
            Pair(set?.size ?: 0, set?.contains(currentUserId) == true)
        }
    }

    fun dapatkanUserId(context: Context? = null): String {
        // Coba ambil dari Supabase auth session
        val authId = try {
            SupabaseClient.instance.auth.currentUserOrNull()?.id
        } catch (e: Exception) {
            null
        }
        if (!authId.isNullOrEmpty()) return authId

        // Fallback: ambil dari SharedPreferences (disimpan saat login)
        val savedId = context?.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
            ?.getString("current_user_id", null)
        if (!savedId.isNullOrEmpty()) return savedId

        return DEFAULT_FALLBACK_USER_ID
    }

    fun bersihkanCacheSesiLokal(context: Context?) {
        context?.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)?.edit()
            ?.remove("current_user_id")
            ?.remove("profile_name")
            ?.remove("profile_full_name")
            ?.remove("profile_email")
            ?.remove("profile_bio")
            ?.remove("profile_image_uri")
            ?.remove("profile_role")
            ?.remove("is_admin")
            ?.remove("unit_preference")
            ?.apply()

        RecipeRepository.berandaResepCache.clear()
        DisukaiFragment.daftarResepDisukai.clear()
        RecipeRepository.draftList.clear()
        RecipeRepository.resepTersimpanList.clear()
    }

    /**
     * Memastikan user yang sedang login/baru mendaftar memiliki baris profil di tabel `users`
     * agar profil, bio, dan relasi foreign key (`user_id`) saat upload resep/postingan selalu valid.
     */
    suspend fun sinkronkanUserKeTabelUsers(
        context: Context? = null,
        preferredUsername: String? = null,
        preferredNamaLengkap: String? = null,
        explicitUserId: String? = null,
        explicitEmail: String? = null,
        explicitPassword: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            try {
                SupabaseClient.instance.auth.awaitInitialization()
            } catch (_: Exception) {}

            val currentUser = SupabaseClient.instance.auth.currentUserOrNull()
            val userId = currentUser?.id ?: explicitUserId?.takeIf { it.isNotBlank() }
                ?: return@withContext Result.failure(
                    IllegalStateException("Sesi login Supabase tidak ditemukan. Silakan login kembali.")
                )

            val email = currentUser?.email?.takeIf { it.isNotBlank() }
                ?: explicitEmail?.takeIf { it.isNotBlank() }
                ?: context?.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
                    ?.getString("profile_email", null)
                    .orEmpty()

            val metaUsername = currentUser?.userMetadata?.get("username")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() && it != "null" }
            val metaNama = currentUser?.userMetadata?.get("nama_lengkap")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() && it != "null" }

            val candidateUsername = preferredUsername?.trim()?.takeIf { it.isNotEmpty() }
                ?: metaUsername
                ?: email.substringBefore("@").takeIf { it.isNotBlank() }
                ?: "baker_${userId.take(6)}"

            val candidateNama = preferredNamaLengkap?.trim()?.takeIf { it.isNotEmpty() }
                ?: metaNama
                ?: candidateUsername

            val existingById = try {
                SupabaseClient.instance.from("users").select {
                    filter { eq("id", userId) }
                    limit(1)
                }.decodeList<JsonObject>()
            } catch (e: CancellationException) {
                throw e
            } catch (eSelect: Exception) {
                Log.w("SUPABASE_USERS", "Catatan cek user id=$userId di public.users: ${eSelect.message}")
                emptyList()
            }

            if (existingById.isNotEmpty()) {
                val row = existingById.first()
                val dbUsername = row.strOrNull("username")
                val dbNama = row.strOrNull("nama_lengkap")
                val patch = buildJsonObject {
                    if (dbUsername.isNullOrEmpty() && candidateUsername.isNotEmpty()) {
                        put("username", candidateUsername)
                    }
                    if (dbNama.isNullOrEmpty() && candidateNama.isNotEmpty()) {
                        put("nama_lengkap", candidateNama)
                    }
                    if (row.strOrNull("email").isNullOrEmpty() && email.isNotEmpty()) {
                        put("email", email)
                    }
                }
                if (patch.isNotEmpty()) {
                    try {
                        SupabaseClient.instance.from("users").update(patch) {
                            filter { eq("id", userId) }
                        }
                    } catch (e: Exception) {
                        Log.w("SUPABASE_USERS", "Catatan patch profil user: ${e.message}")
                    }
                }
                context?.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)?.edit()
                    ?.putString("current_user_id", userId)
                    ?.apply()
                return@withContext Result.success(userId)
            }

            // Password non-null untuk memenuhi constraint kolom password di public.users
            val passwordForDb = explicitPassword?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { "auth_${sha256Short(it)}" }
                ?: "supabase_auth_managed"

            // Belum ada baris di tabel `users` -> lakukan upsert/insert
            fun buildInsertUserPayload(usernameVal: String): JsonObject = buildJsonObject {
                put("id", userId)
                put("username", usernameVal)
                put("nama_lengkap", candidateNama)
                put("email", email.ifEmpty { "${userId.take(8)}@bakerys.local" })
                put("password", passwordForDb)
                put("role", "user")
                put("satuan_pengukuran", "metric")
            }

            try {
                SupabaseClient.instance.from("users").upsert(buildInsertUserPayload(candidateUsername)) {
                    onConflict = "id"
                }
            } catch (eInsert: Exception) {
                val msg = eInsert.message?.lowercase().orEmpty()
                if (msg.contains("username") && (msg.contains("duplicate") || msg.contains("unique") || msg.contains("23505"))) {
                    val uniqueUsername = "${candidateUsername}_${userId.take(4)}"
                    SupabaseClient.instance.from("users").upsert(buildInsertUserPayload(uniqueUsername)) {
                        onConflict = "id"
                    }
                } else {
                    throw eInsert
                }
            }

            // Verifikasi bahwa baris user benar-benar tersimpan di public.users
            val verifyRows = try {
                SupabaseClient.instance.from("users").select(Columns.list("id")) {
                    filter { eq("id", userId) }
                    limit(1)
                }.decodeList<JsonObject>()
            } catch (e: CancellationException) {
                throw e
            } catch (eVerify: Exception) {
                Log.w("SUPABASE_USERS", "Catatan verifikasi insert public.users: ${eVerify.message}")
                emptyList()
            }

            if (verifyRows.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("Baris user belum ditemukan di public.users setelah insert/upsert (cek kebijakan RLS atau constraint tabel users).")
                )
            }

            context?.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)?.edit()
                ?.putString("current_user_id", userId)
                ?.apply()
            Log.d("SUPABASE_USERS", "Berhasil sinkronkan user baru ke tabel users: $userId ($candidateUsername)")
            Result.success(userId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("SUPABASE_USERS", "Gagal sinkronkan user ke tabel users: ${e.message}", e)
            Result.failure(e)
        }
    }

    suspend fun pastikanUserTerdaftarDiTabelUsers(context: Context? = null): Result<String> {
        val savedName = context?.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
            ?.getString("profile_name", null)
        val savedFullName = context?.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
            ?.getString("profile_full_name", null)
        return sinkronkanUserKeTabelUsers(
            context = context,
            preferredUsername = savedName,
            preferredNamaLengkap = savedFullName
        )
    }

    // =========================================================================
    // 1. KELOLA DRAFT (TABEL: draft_resep_admin & draft_postingan_user & LOKAL CACHE)
    // =========================================================================
    fun simpanDraftKeSupabase(
        caption: String,
        gambarUrl: String,
        context: Context? = null,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            val currentUserId = pastikanUserTerdaftarDiTabelUsers(context).getOrElse { dapatkanUserId(context) }
            var berhasil = false

            // 1. Simpan ke tabel draft_resep_admin
            try {
                val draft = DraftResepAdmin(
                    user_id = currentUserId,
                    judul = caption,
                    deskripsi = "",
                    gambar = gambarUrl.ifEmpty { null },
                    status = "draft"
                )
                SupabaseClient.instance.from("draft_resep_admin").insert(draft)
                Log.d("SUPABASE_DRAFT", "Berhasil simpan ke draft_resep_admin: $caption")
                berhasil = true
            } catch (e: Exception) {
                Log.e("SUPABASE_DRAFT", "Gagal simpan ke draft_resep_admin: ${e.message}")
            }

            // 2. Simpan ke tabel draft_postingan_user (jika tabel ada)
            try {
                val dataDraft = buildJsonObject {
                    put("user_id", currentUserId)
                    put("caption", caption)
                    put("gambar_url", gambarUrl)
                }
                SupabaseClient.instance.from("draft_postingan_user").insert(dataDraft)
                Log.d("SUPABASE_DRAFT", "Berhasil simpan ke draft_postingan_user: $caption")
                berhasil = true
            } catch (e: Exception) {
                Log.e("SUPABASE_DRAFT", "Gagal simpan ke draft_postingan_user (mungkin tabel belum ada): ${e.message}")
            }

            onComplete?.invoke(berhasil)
        }
    }

    fun hapusDraftDariSupabase(caption: String, context: Context? = null) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val currentUserId = dapatkanUserId(context)
                // Hapus dari draft_resep_admin
                try {
                    SupabaseClient.instance.from("draft_resep_admin").delete {
                        filter {
                            eq("user_id", currentUserId)
                            eq("judul", caption)
                        }
                    }
                } catch (e: Exception) {
                    Log.e("SUPABASE_DRAFT", "Gagal hapus dari draft_resep_admin: ${e.message}")
                }

                // Hapus dari draft_postingan_user
                SupabaseClient.instance.from("draft_postingan_user").delete {
                    filter {
                        eq("user_id", currentUserId)
                        eq("caption", caption)
                    }
                }
                Log.d("SUPABASE_DRAFT", "Berhasil hapus draft dari Supabase: $caption")
            } catch (e: Exception) {
                Log.e("SUPABASE_DRAFT", "Gagal hapus draft dari Supabase: ${e.message}")
            }
        }
    }

    suspend fun muatDraftResepDariSupabase(context: Context? = null): List<DraftResep> {
        return withContext(Dispatchers.IO) {
            try {
                val currentUserId = dapatkanUserId(context)
                // Coba ambil dari draft_resep terlebih dahulu
                try {
                    val list = SupabaseClient.instance.from("draft_resep")
                        .select {
                            filter { eq("user_id", currentUserId) }
                        }
                        .decodeList<DraftResep>()
                    return@withContext list.sortedByDescending { it.created_at }
                } catch (e1: Exception) {
                    // Fallback ke draft_resep_admin jika tabel di Supabase belum dimigrasi
                    val list = SupabaseClient.instance.from("draft_resep_admin")
                        .select {
                            filter { eq("user_id", currentUserId) }
                        }
                        .decodeList<DraftResep>()
                    return@withContext list.sortedByDescending { it.created_at }
                }
            } catch (e: Exception) {
                Log.e("SUPABASE_DRAFT", "Gagal muat draft resep: ${e.message}")
                emptyList()
            }
        }
    }

    suspend fun muatDraftAdminDariSupabase(context: Context? = null): List<DraftResepAdmin> = muatDraftResepDariSupabase(context)

    fun simpanDaftarDraft(context: Context, list: List<Recipe>) {
        try {
            val jsonArray = JSONArray()
            for (item in list) {
                val obj = JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("description", item.description)
                    put("imageResId", item.imageResId ?: 0)
                    put("imageUri", item.imageUri?.toString() ?: "")
                }
                jsonArray.put(obj)
            }
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_DRAFT, jsonArray.toString())
                .apply()
        } catch (e: Exception) {
            Log.e("STORAGE_ERROR", "Gagal menyimpan draft lokal: ${e.message}")
        }
    }

    fun muatDaftarDraft(context: Context): MutableList<Recipe> {
        val hasil = mutableListOf<Recipe>()
        try {
            val jsonString = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_DRAFT, null) ?: return hasil

            val jsonArray = JSONArray(jsonString)
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val id = obj.optInt("id", (System.currentTimeMillis() % Int.MAX_VALUE).toInt())
                val title = obj.optString("title")
                val description = obj.optString("description")
                val imgRes = obj.optInt("imageResId", 0)
                val uriStr = obj.optString("imageUri")
                val uri = if (uriStr.isNotEmpty()) Uri.parse(uriStr) else null

                hasil.add(
                    Recipe(
                        id = id,
                        title = title,
                        description = description,
                        imageResId = if (imgRes != 0) imgRes else null,
                        imageUri = uri
                    )
                )
            }
        } catch (e: Exception) {
            Log.e("STORAGE_ERROR", "Gagal memuat draft lokal: ${e.message}")
        }
        return hasil
    }

    // =========================================================================
    // 2. KELOLA POSTINGAN UNGGAHAN (TABEL: postingan_users & resep)
    // =========================================================================
    fun simpanPostinganKeSupabase(
        caption: String,
        gambarUrl: String,
        context: Context? = null,
        localFallbackUrl: String? = null,
        onComplete: ((Boolean, String?) -> Unit)? = null
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            val syncResult = pastikanUserTerdaftarDiTabelUsers(context)
            if (syncResult.isFailure) {
                val syncErr = syncResult.exceptionOrNull()
                Log.e("SUPABASE_POST", "Gagal sinkronisasi user sebelum upload postingan: ${syncErr?.message}", syncErr)
                onComplete?.invoke(
                    false,
                    "Gagal menyinkronkan profil akun ke database: ${syncErr?.message ?: "Sesi login tidak valid"}"
                )
                return@launch
            }
            val currentUserId = syncResult.getOrThrow()

            // Masukkan ke tabel postingan_users (khusus feed Jelajah)
            try {
                val dataPost = buildJsonObject {
                    put("user_id", currentUserId)
                    put("caption", caption)
                    put("foto_url", gambarUrl)
                }
                SupabaseClient.instance.from("postingan_users").insert(dataPost)
                Log.d("SUPABASE_POST", "Berhasil simpan ke postingan_users: $caption")
                onComplete?.invoke(true, null)
            } catch (e: Exception) {
                if (isValueTooLongError(e) && !localFallbackUrl.isNullOrBlank() && localFallbackUrl != gambarUrl) {
                    try {
                        val fallbackPost = buildJsonObject {
                            put("user_id", currentUserId)
                            put("caption", caption)
                            put("foto_url", localFallbackUrl)
                        }
                        SupabaseClient.instance.from("postingan_users").insert(fallbackPost)
                        onComplete?.invoke(true, null)
                        return@launch
                    } catch (e2: Exception) {
                        Log.e("SUPABASE_POST", "Gagal fallback simpan ke postingan_users: ${e2.message}", e2)
                        onComplete?.invoke(false, e2.message)
                        return@launch
                    }
                }
                Log.e("SUPABASE_POST", "Gagal simpan ke postingan_users: ${e.message}", e)
                val friendlyMsg = when {
                    e.message?.contains("23503") == true -> "Akun user belum terdaftar di database profil. Silakan buka Profil atau login ulang."
                    e.message?.contains("row-level security", ignoreCase = true) == true ||
                        e.message?.contains("42501") == true -> "Akses ditolak oleh kebijakan RLS Supabase pada tabel postingan_users."
                    else -> e.message
                }
                onComplete?.invoke(false, friendlyMsg)
            }
        }
    }

    // =========================================================================
    // 3. KELOLA KOMENTAR (TABEL: komentar)
    // =========================================================================
    suspend fun dapatkanResepIdValid(targetId: Long?): Long {
        return withContext(Dispatchers.IO) {
            // 1. Jika targetId diberikan dan > 0, cek apakah benar-benar ada di tabel resep
            if (targetId != null && targetId > 0) {
                try {
                    val rows = SupabaseClient.instance.from("resep").select {
                        filter { eq("id", targetId) }
                        limit(1)
                    }.decodeList<JsonObject>()
                    if (rows.isNotEmpty()) {
                        return@withContext targetId
                    }
                } catch (e: Exception) {
                    Log.w("SUPABASE_KOMENTAR", "Cek resep #$targetId gagal: ${e.message}")
                }
            }

            // 2. Query ID resep yang benar-benar ada di tabel resep Supabase
            try {
                val list = SupabaseClient.instance.from("resep").select {
                    limit(1)
                }.decodeList<JsonObject>()
                val firstId = list.firstOrNull()?.get("id")?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                if (firstId != null && firstId > 0) {
                    Log.d("SUPABASE_KOMENTAR", "Menggunakan resepId valid dari database: #$firstId")
                    return@withContext firstId
                }
            } catch (e: Exception) {
                Log.e("SUPABASE_KOMENTAR", "Gagal ambil resepId pertama: ${e.message}")
            }

            // Fallback ID default yang terbukti ada di tabel resep
            21L
        }
    }

    private fun simpanKomentarLokal(
        context: Context?,
        resepId: Long,
        username: String,
        avatarUrl: String?,
        isiKomentar: String
    ) {
        val ctx = context ?: return
        try {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val key = "komentar_post_$resepId"
            val arr = try {
                JSONArray(prefs.getString(key, "[]") ?: "[]")
            } catch (_: Exception) {
                JSONArray()
            }
            val obj = JSONObject().apply {
                put("username", username)
                put("avatar_url", avatarUrl ?: "")
                put("text", isiKomentar)
            }
            arr.put(obj)
            prefs.edit().putString(key, arr.toString()).apply()
        } catch (e: Exception) {
            Log.e("SUPABASE_KOMENTAR", "Gagal simpan komentar lokal: ${e.message}")
        }
    }

    private fun muatKomentarLokal(context: Context?, resepId: Long): List<CommentItem> {
        val ctx = context ?: return emptyList()
        return try {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val arr = JSONArray(prefs.getString("komentar_post_$resepId", "[]") ?: "[]")
            val list = mutableListOf<CommentItem>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val uname = obj.optString("username", "Baker").ifEmpty { "Baker" }
                val text = obj.optString("text", "")
                val avatar = obj.optString("avatar_url", "").takeIf { it.isNotEmpty() }
                if (text.isNotEmpty()) {
                    list.add(CommentItem(username = uname, text = text, avatarUrl = avatar))
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun muatKomentarDariSupabase(resepId: Long, context: Context? = null): List<CommentItem> {
        return withContext(Dispatchers.IO) {
            val hasil = mutableListOf<CommentItem>()
            val targetId = if (resepId > 0L) resepId else dapatkanResepIdValid(null)
            try {
                val listKomen = SupabaseClient.instance.from("komentar").select {
                    filter { eq("resep_id", targetId) }
                }.decodeList<JsonObject>()

                val userProfileCache = HashMap<String, Pair<String, String?>>()

                for ((idx, k) in listKomen.withIndex()) {
                    val isi = k.strOrNull("isi_komentar") ?: continue
                    val userId = k.strOrNull("user_id")
                    var namaUser = "Baker #${idx + 1}"
                    var fotoProfil: String? = null

                    if (!userId.isNullOrEmpty()) {
                        val cached = userProfileCache[userId]
                        if (cached != null) {
                            namaUser = cached.first
                            fotoProfil = cached.second
                        } else {
                            try {
                                val userRow = SupabaseClient.instance.from("users")
                                    .select(Columns.list("username", "nama_lengkap", "foto_profil")) {
                                        filter { eq("id", userId) }
                                        limit(1)
                                    }.decodeList<JsonObject>().firstOrNull()

                                val uName = userRow?.strOrNull("username")
                                val nLengkap = userRow?.strOrNull("nama_lengkap")
                                fotoProfil = userRow?.strOrNull("foto_profil")
                                if (!uName.isNullOrEmpty()) {
                                    namaUser = uName
                                } else if (!nLengkap.isNullOrEmpty()) {
                                    namaUser = nLengkap
                                }
                                userProfileCache[userId] = Pair(namaUser, fotoProfil)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (eUser: Exception) {
                                // Fallback nama default
                            }
                        }
                    }

                    hasil.add(
                        CommentItem(
                            username = namaUser,
                            text = isi,
                            avatarUrl = fotoProfil
                        )
                    )
                }
                Log.d("SUPABASE_KOMENTAR", "Berhasil muat ${hasil.size} komentar untuk id #$targetId")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SUPABASE_KOMENTAR", "Gagal muat komentar #$targetId: ${e.message}")
            }

            // Gabungkan komentar lokal khusus targetId jika ada (mis. fallback FK post Jelajah)
            val lokalList = muatKomentarLokal(context, targetId)
            for (lokal in lokalList) {
                if (hasil.none { it.username == lokal.username && it.text == lokal.text }) {
                    hasil.add(lokal)
                }
            }
            hasil
        }
    }

    suspend fun simpanKomentarKeSupabaseSuspend(
        resepId: Long?,
        isiKomentar: String,
        context: Context? = null
    ): Result<Boolean> {
        return withContext(Dispatchers.IO) {
            val targetResepId = if (resepId != null && resepId > 0L) resepId else dapatkanResepIdValid(null)
            try {
                val currentUserId = dapatkanUserId(context)

                val dataJson = buildJsonObject {
                    put("user_id", currentUserId)
                    put("resep_id", targetResepId)
                    put("isi_komentar", isiKomentar)
                }
                SupabaseClient.instance.from("komentar").insert(dataJson)
                Log.d("SUPABASE_KOMENTAR", "Berhasil simpan komentar pada id #$targetResepId: $isiKomentar")
                Result.success(true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SUPABASE_KOMENTAR", "Gagal simpan komentar #$targetResepId ke Supabase: ${e.message}", e)
                // Simpan ke cache lokal khusus targetResepId agar komentar tetap spesifik per postingan
                val prefs = context?.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
                val uname = prefs?.getString("profile_name", null)?.takeIf { it.isNotBlank() } ?: "Baker"
                val avatar = prefs?.getString("profile_image_uri", null)
                simpanKomentarLokal(context, targetResepId, uname, avatar, isiKomentar)
                Result.success(true)
            }
        }
    }

    fun simpanKomentarKeSupabase(
        resepId: Long? = null,
        isiKomentar: String,
        context: Context? = null,
        onComplete: ((Boolean, String?) -> Unit)? = null
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            val result = simpanKomentarKeSupabaseSuspend(resepId, isiKomentar, context)
            if (result.isSuccess) {
                onComplete?.invoke(true, null)
            } else {
                val msg = result.exceptionOrNull()?.message ?: "Gagal menyimpan komentar ke database"
                onComplete?.invoke(false, msg)
            }
        }
    }

    // =========================================================================
    // 4. KELOLA SUKA / LIKE POSTINGAN (TABEL: suka)
    // =========================================================================
    fun simpanSukaKeSupabase(
        context: Context? = null,
        resepId: Long? = 11L,
        isLiked: Boolean,
        optimisticCount: Int? = null,
        onComplete: ((Int?) -> Unit)? = null
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            val targetResepId = if (resepId != null && resepId > 0) resepId else 11L
            try {
                val currentUserId = dapatkanUserId(context)

                if (isLiked) {
                    val existing = SupabaseClient.instance.from("suka").select {
                        filter {
                            eq("user_id", currentUserId)
                            eq("resep_id", targetResepId)
                        }
                    }.decodeList<JsonObject>()
                    if (existing.isEmpty()) {
                        val dataJson = buildJsonObject {
                            put("user_id", currentUserId)
                            put("resep_id", targetResepId)
                        }
                        SupabaseClient.instance.from("suka").insert(dataJson)
                    }
                    Log.d("SUPABASE_SUKA", "Berhasil like resep/postingan #$targetResepId ke tabel suka")
                } else {
                    SupabaseClient.instance.from("suka").delete {
                        filter {
                            eq("user_id", currentUserId)
                            eq("resep_id", targetResepId)
                        }
                    }
                    Log.d("SUPABASE_SUKA", "Berhasil unlike resep/postingan #$targetResepId dari tabel suka")
                }

                val count = ambilJumlahSukaOrNull(targetResepId)
                if (count != null && (!isLiked || count > 0)) {
                    simpanLikePostLokal(context, targetResepId, isLiked, count)
                    onComplete?.invoke(count)
                } else {
                    val safeCount = optimisticCount ?: count
                    if (safeCount != null) {
                        simpanLikePostLokal(context, targetResepId, isLiked, safeCount)
                    }
                    onComplete?.invoke(null)
                }
            } catch (e: Exception) {
                Log.e("SUPABASE_SUKA", "Gagal update tabel suka (fallback lokal dipakai): ${e.message}")
                if (optimisticCount != null) {
                    simpanLikePostLokal(context, targetResepId, isLiked, optimisticCount)
                }
                // Kembalikan null agar UI tidak menimpa counter optimistik menjadi 0
                onComplete?.invoke(null)
            }
        }
    }

    suspend fun toggleSukaResep(
        context: Context?,
        resepId: Long,
        isLiked: Boolean
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val currentUserId = dapatkanUserId(context)
            var anyMutationSucceeded = false

            if (isLiked) {
                try {
                    val existingDisukai = SupabaseClient.instance.from("resep_disukai").select {
                        filter {
                            eq("user_id", currentUserId)
                            eq("resep_id", resepId)
                        }
                    }.decodeList<JsonObject>()
                    if (existingDisukai.isEmpty()) {
                        SupabaseClient.instance.from("resep_disukai").insert(
                            buildJsonObject {
                                put("user_id", currentUserId)
                                put("resep_id", resepId)
                            }
                        )
                    }
                    anyMutationSucceeded = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("SUPABASE_DISUKAI", "Gagal insert resep_disukai: ${e.message}")
                }

                try {
                    val existingSuka = SupabaseClient.instance.from("suka").select {
                        filter {
                            eq("user_id", currentUserId)
                            eq("resep_id", resepId)
                        }
                    }.decodeList<JsonObject>()
                    if (existingSuka.isEmpty()) {
                        SupabaseClient.instance.from("suka").insert(
                            buildJsonObject {
                                put("user_id", currentUserId)
                                put("resep_id", resepId)
                            }
                        )
                    }
                    anyMutationSucceeded = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("SUPABASE_SUKA", "Gagal insert suka: ${e.message}")
                }
            } else {
                try {
                    SupabaseClient.instance.from("resep_disukai").delete {
                        filter {
                            eq("user_id", currentUserId)
                            eq("resep_id", resepId)
                        }
                    }
                    anyMutationSucceeded = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("SUPABASE_DISUKAI", "Gagal delete resep_disukai: ${e.message}")
                }

                try {
                    SupabaseClient.instance.from("suka").delete {
                        filter {
                            eq("user_id", currentUserId)
                            eq("resep_id", resepId)
                        }
                    }
                    anyMutationSucceeded = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("SUPABASE_SUKA", "Gagal delete suka: ${e.message}")
                }
            }

            if (!anyMutationSucceeded) {
                return@withContext Result.failure(IllegalStateException("Gagal menyinkronkan like ke Supabase"))
            }

            val summary = ambilRingkasanSukaResep(context, listOf(resepId))
            val actualCount = summary[resepId]?.first
                ?: return@withContext Result.failure(IllegalStateException("Gagal mengambil jumlah like aktual"))
            Result.success(actualCount)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun ambilJumlahSukaOrNull(resepId: Long): Int? {
        return withContext(Dispatchers.IO) {
            try {
                val rows = SupabaseClient.instance.from("suka").select(Columns.list("user_id")) {
                    filter { eq("resep_id", resepId) }
                }.decodeList<JsonObject>()
                rows.mapNotNull { it.strOrNull("user_id") }.toSet().size
            } catch (e: Exception) {
                Log.e("SUPABASE_SUKA", "Gagal ambil jumlah suka #$resepId: ${e.message}")
                null
            }
        }
    }

    suspend fun ambilJumlahSuka(resepId: Long): Int {
        return ambilJumlahSukaOrNull(resepId) ?: 0
    }

    suspend fun cekUserMenyukaiPostingan(context: Context?, resepId: Long): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val currentUserId = dapatkanUserId(context)
                val list = SupabaseClient.instance.from("suka").select {
                    filter {
                        eq("user_id", currentUserId)
                        eq("resep_id", resepId)
                    }
                }.decodeList<JsonObject>()
                list.isNotEmpty()
            } catch (e: Exception) {
                false
            }
        }
    }

    // =========================================================================
    // 4B. KELOLA RESEP DISUKAI (TABEL: resep_disukai & LOKAL CACHE)
    // =========================================================================
    fun simpanResepDisukaiKeSupabase(
        context: Context? = null,
        resepId: Long? = 11L,
        isDisukai: Boolean,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val currentUserId = dapatkanUserId(context)
                val targetResepId = if (resepId != null && resepId > 0) resepId else 11L

                if (isDisukai) {
                    val dataJson = buildJsonObject {
                        put("user_id", currentUserId)
                        put("resep_id", targetResepId)
                    }
                    SupabaseClient.instance.from("resep_disukai").insert(dataJson)
                    Log.d("SUPABASE_DISUKAI", "Berhasil simpan resep #$targetResepId ke tabel resep_disukai")
                } else {
                    SupabaseClient.instance.from("resep_disukai").delete {
                        filter {
                            eq("user_id", currentUserId)
                            eq("resep_id", targetResepId)
                        }
                    }
                    Log.d("SUPABASE_DISUKAI", "Berhasil hapus resep #$targetResepId dari tabel resep_disukai")
                }
                onComplete?.invoke(true)
            } catch (e: Exception) {
                Log.e("SUPABASE_DISUKAI", "Gagal update tabel resep_disukai: ${e.message}")
                onComplete?.invoke(false)
            }
        }
    }

    suspend fun muatResepDisukaiDariSupabaseResult(context: Context? = null): Result<List<ResepModel>> {
        return withContext(Dispatchers.IO) {
            try {
                val currentUserId = dapatkanUserId(context)
                val listDisukai = SupabaseClient.instance.from("resep_disukai").select {
                    filter { eq("user_id", currentUserId) }
                }.decodeList<ResepDisukai>()

                val hasil = mutableListOf<ResepModel>()
                for (item in listDisukai) {
                    try {
                        val resepRows = SupabaseClient.instance.from("resep").select {
                            filter { eq("id", item.resep_id) }
                        }.decodeList<JsonObject>()

                        if (resepRows.isNotEmpty()) {
                            val r = resepRows.first()
                            val judul = r.strOrNull("judul") ?: "Resep #${item.resep_id}"
                            val deskripsiRaw = r.strOrNull("deskripsi") ?: ""
                            val waktuPanggang = r.strOrNull("waktu_panggang")?.toIntOrNull()
                            val porsi = r.strOrNull("porsi")
                            val foto = r.strOrNull("gambar")
                                ?: r.strOrNull("foto_url")
                                ?: r.strOrNull("gambar_url")
                            val uri = if (!foto.isNullOrEmpty()) Uri.parse(foto) else null

                            val descFormatted = if (waktuPanggang != null && waktuPanggang > 0) {
                                val porsiStr = if (!porsi.isNullOrEmpty()) " • $porsi" else ""
                                val descSuffix = if (deskripsiRaw.isNotEmpty()) " • $deskripsiRaw" else ""
                                "⏱️ ${waktuPanggang}m$porsiStr$descSuffix"
                            } else {
                                deskripsiRaw
                            }

                            hasil.add(
                                ResepModel(
                                    id = item.resep_id,
                                    judul = judul,
                                    deskripsi = descFormatted,
                                    gambar = if (uri == null) dapatkanGambarResepSesuai(judul) else null,
                                    imageUri = uri,
                                    fotoUrl = foto,
                                    isFavorite = true,
                                    isDisukai = true,
                                    tentang = deskripsiRaw,
                                    waktuPanggang = waktuPanggang,
                                    porsi = porsi
                                )
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e("SUPABASE_DISUKAI", "Gagal muat resep #${item.resep_id}: ${e.message}")
                    }
                }
                if (hasil.isNotEmpty()) {
                    val sukaMap = ambilRingkasanSukaResep(context, hasil.mapNotNull { it.id })
                    for (i in hasil.indices) {
                        val rId = hasil[i].id ?: continue
                        val info = sukaMap[rId]
                        if (info != null) {
                            hasil[i] = hasil[i].copy(likeCount = info.first.coerceAtLeast(1))
                        }
                    }
                }
                Result.success(hasil)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SUPABASE_DISUKAI", "Gagal muat tabel resep_disukai: ${e.message}")
                Result.failure(e)
            }
        }
    }

    suspend fun muatResepDisukaiDariSupabase(context: Context? = null): List<ResepModel> {
        return muatResepDisukaiDariSupabaseResult(context).getOrElse { emptyList() }
    }

    suspend fun ambilDaftarIdResepDisukai(context: Context? = null): Set<Long> {
        return withContext(Dispatchers.IO) {
            try {
                val currentUserId = dapatkanUserId(context)
                val list = SupabaseClient.instance.from("resep_disukai").select {
                    filter { eq("user_id", currentUserId) }
                }.decodeList<ResepDisukai>()
                list.map { it.resep_id }.toSet()
            } catch (e: Exception) {
                emptySet()
            }
        }
    }

    suspend fun cariAtauBuatResep(
        judul: String,
        deskripsi: String,
        gambarUrl: String? = null,
        context: Context? = null
    ): Long? {
        return withContext(Dispatchers.IO) {
            try {
                if (judul.isBlank()) return@withContext null
                val existing = SupabaseClient.instance.from("resep").select {
                    filter { eq("judul", judul) }
                    limit(1)
                }.decodeList<JsonObject>()

                if (existing.isNotEmpty()) {
                    val idVal = existing.first()["id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                    if (idVal != null && idVal > 0) return@withContext idVal
                }

                val currentUserId = dapatkanUserId(context)
                val dataResep = buildJsonObject {
                    put("user_id", currentUserId)
                    put("judul", judul)
                    put("deskripsi", deskripsi)
                    if (!gambarUrl.isNullOrEmpty()) put("gambar", gambarUrl)
                    put("status", "published")
                }
                val inserted = SupabaseClient.instance.from("resep").insert(dataResep) {
                    select()
                }.decodeList<JsonObject>()

                inserted.firstOrNull()?.get("id")?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SUPABASE_RESEP", "Gagal cari/buat resep: ${e.message}")
                null
            }
        }
    }

    fun simpanDaftarDisukai(context: Context, list: List<ResepModel>) {
        try {
            val jsonArray = JSONArray()
            for (item in list) {
                val obj = JSONObject().apply {
                    put("id", item.id ?: 0L)
                    put("judul", item.judul)
                    put("deskripsi", item.deskripsi)
                    put("gambar", item.gambar ?: 0)
                    put("imageUri", item.imageUri?.toString() ?: "")
                    put("fotoUrl", item.fotoUrl ?: "")
                    put("isFavorite", item.isFavorite)
                    put("tentang", item.tentang)
                    put("waktuPanggang", item.waktuPanggang ?: 0)
                    put("porsi", item.porsi ?: "")
                    put("likeCount", item.likeCount)
                }
                jsonArray.put(obj)
            }
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_DISUKAI, jsonArray.toString())
                .apply()
        } catch (e: Exception) {
            Log.e("STORAGE_ERROR", "Gagal menyimpan disukai lokal: ${e.message}")
        }
    }

    fun muatDaftarDisukai(context: Context): MutableList<ResepModel> {
        val hasil = mutableListOf<ResepModel>()
        try {
            val jsonString = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_DISUKAI, null) ?: return hasil

            val jsonArray = JSONArray(jsonString)
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val idVal = obj.optLong("id", 0L)
                val judul = obj.optString("judul")
                val deskripsi = obj.optString("deskripsi")
                val gambarRaw = obj.optInt("gambar", 0)
                val uriStr = obj.optString("imageUri")
                val fotoUrlStr = obj.optString("fotoUrl")
                val uri = if (uriStr.isNotEmpty()) Uri.parse(uriStr) else if (fotoUrlStr.isNotEmpty()) Uri.parse(fotoUrlStr) else null
                val tentang = obj.optString("tentang", "")
                val waktuPanggang = obj.optInt("waktuPanggang", 0).let { if (it > 0) it else null }
                val porsi = obj.optString("porsi", "").ifEmpty { null }
                val likeCount = obj.optInt("likeCount", 0)

                hasil.add(
                    ResepModel(
                        id = if (idVal > 0) idVal else null,
                        judul = judul,
                        deskripsi = deskripsi,
                        gambar = if (gambarRaw != 0) gambarRaw else null,
                        imageUri = uri,
                        fotoUrl = fotoUrlStr.ifEmpty { null },
                        isFavorite = true,
                        isDisukai = true,
                        tentang = tentang,
                        waktuPanggang = waktuPanggang,
                        porsi = porsi,
                        likeCount = likeCount
                    )
                )
            }
        } catch (e: Exception) {
            Log.e("STORAGE_ERROR", "Gagal memuat disukai lokal: ${e.message}")
        }
        return hasil
    }

    // =========================================================================
    // 5. KELOLA FAVORIT / BOOKMARK (TABEL: favorit & LOKAL CACHE)
    // =========================================================================
    fun simpanFavoritKeSupabase(
        context: Context? = null,
        resepId: Long? = 11L,
        isFavorit: Boolean
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val currentUserId = dapatkanUserId(context)
                val targetResepId = if (resepId != null && resepId > 0) resepId else 11L

                if (isFavorit) {
                    val dataJson = buildJsonObject {
                        put("user_id", currentUserId)
                        put("resep_id", targetResepId)
                    }
                    SupabaseClient.instance.from("favorit").insert(dataJson)
                    Log.d("SUPABASE_FAVORIT", "Berhasil simpan resep #$targetResepId ke tabel favorit")
                } else {
                    SupabaseClient.instance.from("favorit").delete {
                        filter {
                            eq("user_id", currentUserId)
                            eq("resep_id", targetResepId)
                        }
                    }
                    Log.d("SUPABASE_FAVORIT", "Berhasil hapus resep #$targetResepId dari tabel favorit")
                }
            } catch (e: Exception) {
                Log.e("SUPABASE_FAVORIT", "Gagal update tabel favorit: ${e.message}")
            }
        }
    }

    fun simpanDaftarTersimpan(context: Context, list: List<Recipe>) {
        try {
            val jsonArray = JSONArray()
            for (item in list) {
                val obj = JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("description", item.description)
                    put("imageResId", item.imageResId ?: 0)
                    put("imageUri", item.imageUri?.toString() ?: "")
                    put("isBookmarked", item.isBookmarked)
                }
                jsonArray.put(obj)
            }
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_TERSIMPAN, jsonArray.toString())
                .apply()
        } catch (e: Exception) {
            Log.e("STORAGE_ERROR", "Gagal menyimpan tersimpan lokal: ${e.message}")
        }
    }

    fun muatDaftarTersimpan(context: Context): MutableList<Recipe> {
        val hasil = mutableListOf<Recipe>()
        try {
            val jsonString = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_TERSIMPAN, null) ?: return hasil

            val jsonArray = JSONArray(jsonString)
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val id = obj.optInt("id", (System.currentTimeMillis() % Int.MAX_VALUE).toInt())
                val title = obj.optString("title")
                val description = obj.optString("description")
                val imgRes = obj.optInt("imageResId", 0)
                val uriStr = obj.optString("imageUri")
                val uri = if (uriStr.isNotEmpty()) Uri.parse(uriStr) else null

                hasil.add(
                    Recipe(
                        id = id,
                        title = title,
                        description = description,
                        imageResId = if (imgRes != 0) imgRes else null,
                        imageUri = uri,
                        isBookmarked = true
                    )
                )
            }
        } catch (e: Exception) {
            Log.e("STORAGE_ERROR", "Gagal memuat tersimpan lokal: ${e.message}")
        }
        return hasil
    }

    // =========================================================================
    // 6. KELOLA PROFIL & PREFERENSI (TABEL: users)
    // =========================================================================
    fun simpanPreferensiKeSupabase(context: Context, kunci: String, nilai: String) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val currentUserId = dapatkanUserId(context)
                val updateJson = buildJsonObject {
                    when (kunci) {
                        "unit_preference" -> put("satuan_pengukuran", nilai)
                        "temp_preference" -> put("standar_suhu", nilai)
                        "scale_preference" -> put("skala_presisi", nilai)
                        "profile_image_uri" -> put("foto_profil", nilai)
                    }
                }
                SupabaseClient.instance.from("users").update(updateJson) {
                    filter { eq("id", currentUserId) }
                }
                Log.d("SUPABASE_USERS", "Berhasil update preferensi $kunci: $nilai ke tabel users!")
            } catch (e: Exception) {
                Log.e("SUPABASE_USERS", "Gagal update preferensi ke tabel users: ${e.message}")
            }
        }
    }

    // =========================================================================
    // 7. KELOLA KATEGORI (TABEL: kategori)
    // =========================================================================
    suspend fun ambilDaftarKategori(): List<Kategori> {
        return withContext(Dispatchers.IO) {
            try {
                SupabaseClient.instance.from("kategori")
                    .select()
                    .decodeList<Kategori>()
            } catch (e: Exception) {
                Log.e("SUPABASE_KATEGORI", "Gagal memuat kategori: ${e.message}")
                emptyList()
            }
        }
    }

    // =========================================================================
    // 8. KELOLA BAHAN RESEP (TABEL: bahan_resep)
    // =========================================================================
    suspend fun ambilBahanResep(resepId: Long): List<BahanResep> {
        return withContext(Dispatchers.IO) {
            try {
                SupabaseClient.instance.from("bahan_resep").select {
                    filter { eq("resep_id", resepId) }
                }.decodeList<BahanResep>()
            } catch (e: Exception) {
                Log.e("SUPABASE_BAHAN", "Gagal memuat bahan_resep #$resepId: ${e.message}")
                emptyList()
            }
        }
    }

    fun simpanBahanResep(bahan: BahanResep, onComplete: ((Boolean) -> Unit)? = null) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SupabaseClient.instance.from("bahan_resep").insert(bahan)
                Log.d("SUPABASE_BAHAN", "Berhasil simpan bahan: ${bahan.nama_bahan}")
                onComplete?.invoke(true)
            } catch (e: Exception) {
                Log.e("SUPABASE_BAHAN", "Gagal simpan bahan: ${e.message}")
                onComplete?.invoke(false)
            }
        }
    }

    // =========================================================================
    // 9. KELOLA LANGKAH RESEP (TABEL: langkah_resep)
    // =========================================================================
    suspend fun ambilLangkahResep(resepId: Long): List<LangkahResep> {
        return withContext(Dispatchers.IO) {
            try {
                SupabaseClient.instance.from("langkah_resep").select {
                    filter { eq("resep_id", resepId) }
                }.decodeList<LangkahResep>().sortedBy { it.nomor_langkah }
            } catch (e: Exception) {
                Log.e("SUPABASE_LANGKAH", "Gagal memuat langkah_resep #$resepId: ${e.message}")
                emptyList()
            }
        }
    }

    fun simpanLangkahResep(langkah: LangkahResep, onComplete: ((Boolean) -> Unit)? = null) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                SupabaseClient.instance.from("langkah_resep").insert(langkah)
                Log.d("SUPABASE_LANGKAH", "Berhasil simpan langkah ${langkah.nomor_langkah}")
                onComplete?.invoke(true)
            } catch (e: Exception) {
                Log.e("SUPABASE_LANGKAH", "Gagal simpan langkah: ${e.message}")
                onComplete?.invoke(false)
            }
        }
    }

    // =========================================================================
    // 10. KELOLA TIMER RESEP (TABEL: timer_resep)
    // =========================================================================
    fun simpanAtauUpdateTimerKeSupabase(
        resepId: Long,
        durasiAwalMenit: Int,
        sisaDetik: Int,
        status: String,
        context: Context? = null
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val currentUserId = dapatkanUserId(context)
                val dataTimer = buildJsonObject {
                    put("user_id", currentUserId)
                    put("resep_id", resepId)
                    put("durasi_awal_menit", durasiAwalMenit)
                    put("sisa_detik", sisaDetik)
                    put("status", status)
                }
                SupabaseClient.instance.from("timer_resep").insert(dataTimer)
                Log.d("SUPABASE_TIMER", "Berhasil simpan status timer resep #$resepId: $status ($sisaDetik s)")
            } catch (e: Exception) {
                Log.e("SUPABASE_TIMER", "Gagal simpan timer: ${e.message}")
            }
        }
    }

    suspend fun ambilStatusTimerDariSupabase(resepId: Long, context: Context? = null): TimerResep? {
        return withContext(Dispatchers.IO) {
            try {
                val currentUserId = dapatkanUserId(context)
                SupabaseClient.instance.from("timer_resep").select {
                    filter {
                        eq("user_id", currentUserId)
                        eq("resep_id", resepId)
                    }
                    order("id", Order.DESCENDING)
                    limit(1)
                }.decodeList<TimerResep>().firstOrNull()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SUPABASE_TIMER", "Gagal ambil timer: ${e.message}")
                null
            }
        }
    }

    // =========================================================================
    // 11. KELOLA NOTIFIKASI (TABEL: notifikasi)
    // =========================================================================
    fun simpanNotifikasiKeSupabase(pesan: String, context: Context? = null) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val currentUserId = dapatkanUserId(context)
                val dataNotif = buildJsonObject {
                    put("user_id", currentUserId)
                    put("pesan", pesan)
                    put("is_read", false)
                }
                SupabaseClient.instance.from("notifikasi").insert(dataNotif)
                Log.d("SUPABASE_NOTIF", "Berhasil simpan notifikasi: $pesan")
            } catch (e: Exception) {
                Log.e("SUPABASE_NOTIF", "Gagal simpan notifikasi: ${e.message}")
            }
        }
    }

    suspend fun ambilNotifikasiDariSupabase(context: Context? = null): List<NotifikasiSupabase> {
        return withContext(Dispatchers.IO) {
            try {
                val currentUserId = dapatkanUserId(context)
                SupabaseClient.instance.from("notifikasi").select {
                    filter { eq("user_id", currentUserId) }
                    order("id", Order.DESCENDING)
                }.decodeList<NotifikasiSupabase>()
            } catch (e: Exception) {
                Log.e("SUPABASE_NOTIF", "Gagal memuat notifikasi: ${e.message}")
                emptyList()
            }
        }
    }

    suspend fun tandaiSemuaNotifikasiDibaca(context: Context? = null): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val currentUserId = dapatkanUserId(context)
                val updateData = buildJsonObject {
                    put("is_read", true)
                }
                SupabaseClient.instance.from("notifikasi").update(updateData) {
                    filter { eq("user_id", currentUserId) }
                }
                Log.d("SUPABASE_NOTIF", "Semua notifikasi user $currentUserId ditandai sudah dibaca")
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SUPABASE_NOTIF", "Gagal tandai semua notifikasi dibaca: ${e.message}")
                false
            }
        }
    }

    suspend fun hapusSemuaNotifikasi(context: Context? = null): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val currentUserId = dapatkanUserId(context)
                SupabaseClient.instance.from("notifikasi").delete {
                    filter { eq("user_id", currentUserId) }
                }
                Log.d("SUPABASE_NOTIF", "Semua notifikasi user $currentUserId dihapus")
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SUPABASE_NOTIF", "Gagal hapus semua notifikasi: ${e.message}")
                false
            }
        }
    }

    // =========================================================================
    // 12. UPLOAD & PUBLIKASI RESEP (TABEL: resep, bahan_resep, langkah_resep, draft_resep)
    // =========================================================================
    suspend fun publikasikanResepResult(
        resep: ResepSupabase,
        listBahan: List<BahanResep>,
        listLangkah: List<LangkahResep>,
        context: Context? = null,
        localFallbackGambar: String? = null
    ): Result<Long> {
        return withContext(Dispatchers.IO) {
            try {
                // Pastikan user terdaftar di tabel `users` agar FK user_id tidak gagal pada akun baru
                val syncResult = pastikanUserTerdaftarDiTabelUsers(context)
                if (syncResult.isFailure) {
                    val syncErr = syncResult.exceptionOrNull()
                    Log.e("SUPABASE_RESEP", "Gagal sinkronisasi user sebelum publikasi resep: ${syncErr?.message}", syncErr)
                    return@withContext Result.failure(
                        syncErr ?: IllegalStateException("Gagal menyinkronkan profil akun ke tabel users.")
                    )
                }
                val validUserId = syncResult.getOrThrow()

                fun buildResepPayload(gambarVal: String?): JsonObject = buildJsonObject {
                    put("user_id", validUserId)
                    resep.kategori_id?.let { put("kategori_id", it) }
                    put("judul", resep.judul)
                    resep.deskripsi?.let { put("deskripsi", it) }
                    gambarVal?.let { put("gambar", it) }
                    resep.waktu_panggang?.let { put("waktu_panggang", it) }
                    resep.porsi?.let { put("porsi", it) }
                    // Selalu kirim status secara eksplisit agar tidak tersimpan NULL oleh encodeDefaults=false
                    put("status", resep.status?.takeIf { it.isNotBlank() } ?: "published")
                    resep.bahan_utama?.let { put("bahan_utama", it) }
                    resep.takaran_gram?.let { put("takaran_gram", it) }
                    resep.takaran_sendok?.let { put("takaran_sendok", it) }
                    resep.bahan_pengganti?.let { put("bahan_pengganti", it) }
                    resep.langkah_memasak?.let { put("langkah_memasak", it) }
                    resep.timer_id?.let { put("timer_id", it) }
                }

                // 1. Insert ke tabel resep
                val insertedResep = try {
                    SupabaseClient.instance.from("resep").insert(buildResepPayload(resep.gambar)) {
                        select()
                    }.decodeList<JsonObject>()
                } catch (eInsert: Exception) {
                    if (isValueTooLongError(eInsert) && !localFallbackGambar.isNullOrBlank() && localFallbackGambar != resep.gambar) {
                        SupabaseClient.instance.from("resep").insert(buildResepPayload(localFallbackGambar)) {
                            select()
                        }.decodeList<JsonObject>()
                    } else {
                        throw eInsert
                    }
                }

                val newResepId = insertedResep.firstOrNull()?.get("id")?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                if (newResepId != null && newResepId > 0) {
                    // 2 & 3. Batch insert bahan_resep & langkah_resep secara paralel
                    coroutineScope {
                        val bahanJob = async {
                            if (listBahan.isNotEmpty()) {
                                try {
                                    val batchBahan = listBahan.map { it.copy(resep_id = newResepId) }
                                    SupabaseClient.instance.from("bahan_resep").insert(batchBahan)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Log.e("SUPABASE_RESEP", "Gagal batch insert bahan: ${e.message}")
                                }
                            }
                        }
                        val langkahJob = async {
                            if (listLangkah.isNotEmpty()) {
                                try {
                                    val batchLangkah = listLangkah.map { it.copy(resep_id = newResepId) }
                                    SupabaseClient.instance.from("langkah_resep").insert(batchLangkah)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Log.e("SUPABASE_RESEP", "Gagal batch insert langkah: ${e.message}")
                                }
                            }
                        }
                        bahanJob.await()
                        langkahJob.await()
                    }
                    Log.d("SUPABASE_RESEP", "Berhasil publikasikan resep #$newResepId secara batch paralel")
                    return@withContext Result.success(newResepId)
                }
                Result.failure(IllegalStateException("Database tidak mengembalikan ID resep baru."))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SUPABASE_RESEP", "Gagal publikasikan resep: ${e.message}", e)
                val friendlyMsg = when {
                    e.message?.contains("23503") == true -> "Akun belum tersinkron dengan tabel users (foreign key user_id). Silakan buka Profil atau login ulang."
                    e.message?.contains("row-level security", ignoreCase = true) == true ||
                        e.message?.contains("42501") == true -> "Akses ditolak oleh kebijakan RLS Supabase pada tabel resep."
                    else -> e.message ?: "Gagal menyimpan resep ke database"
                }
                Result.failure(IllegalStateException(friendlyMsg, e))
            }
        }
    }

    suspend fun publikasikanResep(
        resep: ResepSupabase,
        listBahan: List<BahanResep>,
        listLangkah: List<LangkahResep>
    ): Long? = publikasikanResepResult(resep, listBahan, listLangkah).getOrNull()

    // Alias untuk kompatibilitas
    suspend fun publikasikanResepAdmin(
        resep: ResepSupabase,
        listBahan: List<BahanResep>,
        listLangkah: List<LangkahResep>
    ): Long? = publikasikanResep(resep, listBahan, listLangkah)

    suspend fun simpanDraftResep(draft: DraftResep): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                // Prioritaskan tabel draft_resep
                try {
                    SupabaseClient.instance.from("draft_resep").insert(draft)
                    Log.d("SUPABASE_DRAFT", "Berhasil simpan ke draft_resep: ${draft.judul}")
                    return@withContext true
                } catch (e1: Exception) {
                    // Fallback jika database Supabase belum selesai dimigrasi dari draft_resep_admin
                    SupabaseClient.instance.from("draft_resep_admin").insert(draft)
                    Log.d("SUPABASE_DRAFT", "Berhasil simpan ke draft_resep_admin (fallback): ${draft.judul}")
                    return@withContext true
                }
            } catch (e: Exception) {
                Log.e("SUPABASE_DRAFT", "Gagal simpan draft resep: ${e.message}")
                false
            }
        }
    }

    suspend fun simpanDraftResepAdmin(draft: DraftResepAdmin): Boolean = simpanDraftResep(draft)

    suspend fun hapusDraftResep(
        draftId: String?,
        draftJudul: String? = null,
        context: Context? = null
    ): Boolean {
        return withContext(Dispatchers.IO) {
            var anySuccess = false
            val currentUserId = if (context != null) dapatkanUserId(context) else null
            // 1. Coba hapus dari draft_resep
            try {
                if (!draftId.isNullOrEmpty()) {
                    SupabaseClient.instance.from("draft_resep").delete {
                        filter { eq("id", draftId) }
                    }
                    anySuccess = true
                }
            } catch (e: Exception) {
                Log.d("SUPABASE_DRAFT", "Hapus draft_resep id: ${e.message}")
            }
            try {
                if (!draftJudul.isNullOrEmpty()) {
                    SupabaseClient.instance.from("draft_resep").delete {
                        filter {
                            eq("judul", draftJudul)
                            if (!currentUserId.isNullOrEmpty()) eq("user_id", currentUserId)
                        }
                    }
                    anySuccess = true
                }
            } catch (e: Exception) {
                Log.d("SUPABASE_DRAFT", "Hapus draft_resep judul: ${e.message}")
            }

            // 2. Coba hapus dari draft_resep_admin (fallback / tabel utama admin)
            try {
                if (!draftId.isNullOrEmpty()) {
                    SupabaseClient.instance.from("draft_resep_admin").delete {
                        filter { eq("id", draftId) }
                    }
                    anySuccess = true
                }
            } catch (e: Exception) {
                Log.d("SUPABASE_DRAFT", "Hapus draft_resep_admin id: ${e.message}")
            }
            try {
                if (!draftJudul.isNullOrEmpty()) {
                    SupabaseClient.instance.from("draft_resep_admin").delete {
                        filter {
                            eq("judul", draftJudul)
                            if (!currentUserId.isNullOrEmpty()) eq("user_id", currentUserId)
                        }
                    }
                    anySuccess = true
                }
            } catch (e: Exception) {
                Log.d("SUPABASE_DRAFT", "Hapus draft_resep_admin judul: ${e.message}")
            }

            Log.d("SUPABASE_DRAFT", "Selesai proses hapus draft: id=$draftId, judul=$draftJudul")
            anySuccess
        }
    }

    suspend fun hapusDraftResepAdmin(draftId: String?, draftJudul: String? = null): Boolean = hapusDraftResep(draftId, draftJudul)

    // =========================================================================
    // 13. SINKRONISASI RESEP UTAMA UNTUK BERANDA & DETAIL (TABEL: resep)
    // =========================================================================
    suspend fun ambilDetailResepDariSupabase(resepId: Long): Pair<ResepSupabase, String?>? {
        return withContext(Dispatchers.IO) {
            try {
                val rows = SupabaseClient.instance.from("resep").select {
                    filter { eq("id", resepId) }
                    limit(1)
                }.decodeList<JsonObject>()
                val item = rows.firstOrNull() ?: return@withContext null

                val userId = item.strOrNull("user_id") ?: ""
                val judul = item.strOrNull("judul") ?: ""
                val resep = ResepSupabase(
                    id = item["id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
                    user_id = userId,
                    kategori_id = item["kategori_id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
                    judul = judul,
                    deskripsi = item.strOrNull("deskripsi"),
                    gambar = item.strOrNull("gambar")
                        ?: item.strOrNull("foto_url")
                        ?: item.strOrNull("gambar_url"),
                    waktu_panggang = item["waktu_panggang"]?.jsonPrimitive?.contentOrNull?.toIntOrNull(),
                    porsi = item.strOrNull("porsi"),
                    status = item.strOrNull("status"),
                    bahan_utama = item.strOrNull("bahan_utama"),
                    takaran_gram = item.strOrNull("takaran_gram"),
                    takaran_sendok = item.strOrNull("takaran_sendok"),
                    bahan_pengganti = item.strOrNull("bahan_pengganti"),
                    langkah_memasak = item.strOrNull("langkah_memasak"),
                    timer_id = item["timer_id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
                    created_at = item.strOrNull("created_at"),
                    updated_at = item.strOrNull("updated_at")
                )

                var authorName: String? = null
                if (userId.isNotEmpty()) {
                    try {
                        val userRows = SupabaseClient.instance.from("users")
                            .select(Columns.list("nama_lengkap", "username")) {
                                filter { eq("id", userId) }
                                limit(1)
                            }.decodeList<JsonObject>()
                        val u = userRows.firstOrNull()
                        authorName = u?.strOrNull("nama_lengkap") ?: u?.strOrNull("username")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                }

                Pair(resep, authorName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SUPABASE_DETAIL", "Gagal ambil detail resep #$resepId: ${e.message}")
                null
            }
        }
    }

    suspend fun ambilStatistikProfil(userId: String): Pair<Int, Int> {
        return withContext(Dispatchers.IO) {
            coroutineScope {
                val uploadedDeferred = async {
                    try {
                        val rows = SupabaseClient.instance.from("resep")
                            .select(Columns.list("id", "status")) {
                                filter { eq("user_id", userId) }
                            }.decodeList<JsonObject>()
                        rows.count {
                            val st = it.strOrNull("status")
                            !st.equals("draft", ignoreCase = true)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        0
                    }
                }
                val draftDeferred = async {
                    var totalDraft = 0
                    try {
                        val dResep = SupabaseClient.instance.from("draft_resep")
                            .select(Columns.list("id")) {
                                filter { eq("user_id", userId) }
                            }.decodeList<JsonObject>()
                        totalDraft += dResep.size
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        try {
                            val dAdmin = SupabaseClient.instance.from("draft_resep_admin")
                                .select(Columns.list("id")) {
                                    filter { eq("user_id", userId) }
                                }.decodeList<JsonObject>()
                            totalDraft += dAdmin.size
                        } catch (_: Exception) {}
                    }
                    try {
                        val dPost = SupabaseClient.instance.from("draft_postingan_user")
                            .select(Columns.list("id")) {
                                filter { eq("user_id", userId) }
                            }.decodeList<JsonObject>()
                        totalDraft += dPost.size
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {}
                    totalDraft
                }
                Pair(uploadedDeferred.await(), draftDeferred.await())
            }
        }
    }

    suspend fun ambilResepBerandaDariSupabase(): List<ResepModel> {
        return withContext(Dispatchers.IO) {
            val hasil = mutableListOf<ResepModel>()
            try {
                val listData = SupabaseClient.instance.from("resep")
                    .select {
                        order("id", Order.DESCENDING)
                    }
                    .decodeList<JsonObject>()

                for (item in listData) {
                    val status = item.strOrNull("status")
                    if (status != null && (status.equals("draft", ignoreCase = true) || status.equals("hidden", ignoreCase = true))) continue

                    val idVal = item["id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: continue
                    val judul = item.strOrNull("judul") ?: continue
                    val deskripsiRaw = item.strOrNull("deskripsi") ?: ""
                    val waktuPanggangInt = item["waktu_panggang"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                    val porsi = item.strOrNull("porsi")
                    val foto = item.strOrNull("gambar")
                        ?: item.strOrNull("foto_url")
                        ?: item.strOrNull("gambar_url")
                    val uri = if (!foto.isNullOrEmpty()) {
                        try { Uri.parse(foto) } catch (e: Exception) { null }
                    } else null

                    val descFormatted = if (waktuPanggangInt != null && waktuPanggangInt > 0) {
                        val porsiStr = if (!porsi.isNullOrEmpty()) " • $porsi" else ""
                        val descSuffix = if (deskripsiRaw.isNotEmpty()) " • $deskripsiRaw" else ""
                        "⏱️ ${waktuPanggangInt}m$porsiStr$descSuffix"
                    } else {
                        deskripsiRaw
                    }

                    hasil.add(
                        ResepModel(
                            id = idVal,
                            judul = judul,
                            deskripsi = descFormatted,
                            gambar = if (uri == null) dapatkanGambarResepSesuai(judul) else null,
                            imageUri = uri,
                            fotoUrl = foto,
                            tentang = deskripsiRaw,
                            waktuPanggang = waktuPanggangInt,
                            porsi = porsi,
                            createdAt = item.strOrNull("created_at")
                        )
                    )
                }
            } catch (e: Exception) {
                Log.e("SUPABASE_BERANDA", "Gagal muat resep beranda dari Supabase: ${e.message}")
            }
            hasil
        }
    }

    // =========================================================================
    // 14. PANEL MODERATOR: MODERASI KONTEN (resep, postingan_users, komentar)
    // =========================================================================
    suspend fun ambilSemuaKontenModerasi(): List<KontenModerasi> {
        return withContext(Dispatchers.IO) {
            coroutineScope {
                val usersDeferred = async {
                    val map = HashMap<String, UserModerasi>()
                    try {
                        val userRows = SupabaseClient.instance.from("users")
                            .select(Columns.list("id", "username", "nama_lengkap", "email", "role"))
                            .decodeList<JsonObject>()
                        for (u in userRows) {
                            val id = u.strOrNull("id") ?: continue
                            map[id] = UserModerasi(
                                id = id,
                                username = u.strOrNull("username") ?: "",
                                namaLengkap = u.strOrNull("nama_lengkap"),
                                email = u.strOrNull("email") ?: "",
                                role = u.strOrNull("role") ?: "user"
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e("SUPABASE_MODERASI", "Gagal ambil users untuk info pemilik: ${e.message}")
                    }
                    map
                }

                // Jalankan 3 query tabel konten secara paralel dengan kolom spesifik
                val resepDeferred = async {
                    val resepList = mutableListOf<KontenModerasi>()
                    try {
                        val resepRows = SupabaseClient.instance.from("resep")
                            .select(Columns.list("id", "judul", "deskripsi", "status", "user_id", "created_at"))
                            .decodeList<JsonObject>()
                        for (r in resepRows) {
                            val idVal = r["id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                            val judul = r.strOrNull("judul") ?: "Resep #${idVal ?: 0}"
                            val deskripsi = r.strOrNull("deskripsi") ?: ""
                            val status = r.strOrNull("status") ?: "published"
                            val userId = r.strOrNull("user_id")
                            val createdAt = r.strOrNull("created_at")

                            resepList.add(
                                KontenModerasi(
                                    id = (idVal ?: 0L).toString(),
                                    rawId = idVal,
                                    tipe = "RESEP",
                                    judul = judul,
                                    deskripsi = deskripsi,
                                    status = status,
                                    userId = userId,
                                    createdAt = createdAt
                                )
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e("SUPABASE_MODERASI", "Gagal ambil resep untuk moderasi: ${e.message}")
                    }
                    resepList
                }

                val postDeferred = async {
                    val postList = mutableListOf<KontenModerasi>()
                    try {
                        val postRows = SupabaseClient.instance.from("postingan_users")
                            .select(Columns.list("id", "caption", "user_id", "created_at"))
                            .decodeList<JsonObject>()
                        for (p in postRows) {
                            val idVal = p["id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                            val caption = p.strOrNull("caption") ?: "(Postingan tanpa teks)"
                            val userId = p.strOrNull("user_id")
                            val createdAt = p.strOrNull("created_at")

                            postList.add(
                                KontenModerasi(
                                    id = (idVal ?: 0L).toString(),
                                    rawId = idVal,
                                    tipe = "POSTINGAN",
                                    judul = caption,
                                    deskripsi = "Postingan kreasi pengguna",
                                    status = "aktif",
                                    userId = userId,
                                    createdAt = createdAt
                                )
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e("SUPABASE_MODERASI", "Gagal ambil postingan untuk moderasi: ${e.message}")
                    }
                    postList
                }

                val komenDeferred = async {
                    val komenList = mutableListOf<KontenModerasi>()
                    try {
                        val komenRows = SupabaseClient.instance.from("komentar")
                            .select(Columns.list("id", "resep_id", "isi_komentar", "user_id", "created_at"))
                            .decodeList<JsonObject>()
                        for (k in komenRows) {
                            val idVal = k["id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                            val resepId = k.strOrNull("resep_id") ?: "?"
                            val isi = k.strOrNull("isi_komentar") ?: ""
                            val userId = k.strOrNull("user_id")
                            val createdAt = k.strOrNull("created_at")

                            komenList.add(
                                KontenModerasi(
                                    id = (idVal ?: 0L).toString(),
                                    rawId = idVal,
                                    tipe = "KOMENTAR",
                                    judul = "Komentar pada Resep #$resepId",
                                    deskripsi = isi,
                                    status = "aktif",
                                    userId = userId,
                                    createdAt = createdAt
                                )
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e("SUPABASE_MODERASI", "Gagal ambil komentar untuk moderasi: ${e.message}")
                    }
                    komenList
                }

                val usersMap = usersDeferred.await()
                val rawList = mutableListOf<KontenModerasi>()
                rawList.addAll(resepDeferred.await())
                rawList.addAll(postDeferred.await())
                rawList.addAll(komenDeferred.await())

                rawList.map { item ->
                    val owner = item.userId?.let { usersMap[it] }
                    if (owner != null) {
                        item.copy(
                            ownerUsername = owner.username.ifEmpty { null },
                            ownerNamaLengkap = owner.namaLengkap,
                            ownerEmail = owner.email.ifEmpty { null },
                            ownerRole = owner.role
                        )
                    } else {
                        item
                    }
                }.reversed()
            }
        }
    }

    suspend fun sembunyikanResepModerasi(resepId: Long, sembunyikan: Boolean): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val newStatus = if (sembunyikan) "hidden" else "published"
                val updateData = buildJsonObject {
                    put("status", newStatus)
                }
                SupabaseClient.instance.from("resep").update(updateData) {
                    filter { eq("id", resepId) }
                }
                Log.d("SUPABASE_MODERASI", "Resep #$resepId berhasil diubah status menjadi $newStatus")
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SUPABASE_MODERASI", "Gagal ubah status resep #$resepId: ${e.message}")
                false
            }
        }
    }

    private suspend fun hapusByFilter(table: String, column: String, value: Long) {
        try {
            SupabaseClient.instance.from(table).delete {
                filter { eq(column, value) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("SUPABASE_CASCADE", "Catatan hapus $table ($column=$value): ${e.message}")
        }
    }

    private suspend fun hapusByFilterStr(table: String, column: String, value: String) {
        try {
            SupabaseClient.instance.from(table).delete {
                filter { eq(column, value) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("SUPABASE_CASCADE", "Catatan hapus $table ($column=$value): ${e.message}")
        }
    }

    private suspend fun hapusRelasiDanResep(resepId: Long) = coroutineScope {
        val childTables = listOf(
            "bahan_resep",
            "langkah_resep",
            "suka",
            "resep_disukai",
            "komentar",
            "timer_resep",
            "favorit"
        )
        val jobs = childTables.map { tbl ->
            async { hapusByFilter(tbl, "resep_id", resepId) }
        }
        jobs.forEach { it.await() }

        SupabaseClient.instance.from("resep").delete {
            filter { eq("id", resepId) }
        }
    }

    suspend fun hapusKontenModerasi(tipe: String, rawId: Long?): Boolean {
        return withContext(Dispatchers.IO) {
            val targetId = rawId ?: return@withContext false
            try {
                when (tipe) {
                    "RESEP" -> {
                        hapusRelasiDanResep(targetId)
                    }
                    "POSTINGAN" -> {
                        coroutineScope {
                            val sJob = async { hapusByFilter("suka", "resep_id", targetId) }
                            val kJob = async { hapusByFilter("komentar", "resep_id", targetId) }
                            sJob.await()
                            kJob.await()
                        }

                        SupabaseClient.instance.from("postingan_users").delete {
                            filter { eq("id", targetId) }
                        }
                    }
                    "KOMENTAR" -> {
                        SupabaseClient.instance.from("komentar").delete {
                            filter { eq("id", targetId) }
                        }
                    }
                }
                Log.d("SUPABASE_MODERASI", "Berhasil hapus konten $tipe #$targetId")
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SUPABASE_MODERASI", "Gagal hapus konten $tipe #$targetId: ${e.message}")
                false
            }
        }
    }

    // =========================================================================
    // 15. PANEL MODERATOR: MANAJEMEN PENGGUNA (tabel: users)
    // =========================================================================
    suspend fun ambilSemuaUserModerasi(): List<UserModerasi> {
        return withContext(Dispatchers.IO) {
            val list = mutableListOf<UserModerasi>()
            try {
                val userRows = SupabaseClient.instance.from("users").select().decodeList<JsonObject>()
                for (u in userRows) {
                    val id = u.strOrNull("id") ?: continue
                    val username = u.strOrNull("username") ?: ""
                    val namaLengkap = u.strOrNull("nama_lengkap")
                    val email = u.strOrNull("email") ?: ""
                    val role = u.strOrNull("role") ?: "user"
                    val foto = u.strOrNull("foto_profil")

                    list.add(
                        UserModerasi(
                            id = id,
                            username = username,
                            namaLengkap = namaLengkap,
                            email = email,
                            role = role,
                            fotoProfil = foto
                        )
                    )
                }
            } catch (e: Exception) {
                Log.e("SUPABASE_MODERASI", "Gagal ambil daftar user: ${e.message}")
            }
            list
        }
    }

    suspend fun ubahStatusBlokirUser(userId: String, blokir: Boolean): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val newRole = if (blokir) "blocked" else "user"
                val updateData = buildJsonObject {
                    put("role", newRole)
                }
                SupabaseClient.instance.from("users").update(updateData) {
                    filter { eq("id", userId) }
                }
                Log.d("SUPABASE_MODERASI", "Status role user $userId diubah menjadi $newRole")
                true
            } catch (e: Exception) {
                Log.e("SUPABASE_MODERASI", "Gagal ubah status user $userId: ${e.message}")
                false
            }
        }
    }

    suspend fun hapusUserModerasi(userId: String): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                // 1. Ambil semua resep milik user lalu hapus beserta relasi anak (tanpa orphan)
                val userResepRows = try {
                    SupabaseClient.instance.from("resep")
                        .select(Columns.list("id")) {
                            filter { eq("user_id", userId) }
                        }.decodeList<JsonObject>()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                for (row in userResepRows) {
                    val resepId = row["id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: continue
                    try {
                        hapusRelasiDanResep(resepId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {}
                }

                // 2. Hapus relasi user di tabel lainnya secara paralel
                coroutineScope {
                    val tables = listOf(
                        "suka",
                        "resep_disukai",
                        "favorit",
                        "timer_resep",
                        "komentar",
                        "notifikasi",
                        "draft_resep",
                        "draft_resep_admin",
                        "draft_postingan_user",
                        "postingan_users"
                    )
                    val jobs = tables.map { tbl ->
                        async { hapusByFilterStr(tbl, "user_id", userId) }
                    }
                    jobs.forEach { it.await() }
                }

                // 3. Hapus akun dari tabel users
                SupabaseClient.instance.from("users").delete {
                    filter { eq("id", userId) }
                }
                Log.d("SUPABASE_MODERASI", "Berhasil menghapus user $userId beserta seluruh relasi datanya")
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SUPABASE_MODERASI", "Gagal menghapus user $userId: ${e.message}")
                false
            }
        }
    }
}
