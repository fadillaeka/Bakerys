package com.example.bakerys

import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

class KomentarBottomSheet(
    private val commentsList: MutableList<CommentItem>,
    private val resepId: Long = 11L
) : BottomSheetDialogFragment() {

    private lateinit var adapter: KomentarAdapter

    // Palet variasi warna avatar
    private val avatarColors = listOf(
        Color.parseColor("#B8383B"),
        Color.parseColor("#D87070"),
        Color.parseColor("#E57373"),
        Color.parseColor("#C62828"),
        Color.parseColor("#6D1B1B"),
        Color.parseColor("#E53935")
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.dialog_komentar, container, false)

        val btnClose = view.findViewById<ImageView>(R.id.btnCloseComment)
        val etComment = view.findViewById<EditText>(R.id.etAddComment)
        val btnSend = view.findViewById<ImageView>(R.id.btnSendComment)
        val rvComments = view.findViewById<RecyclerView>(R.id.rvComments)
        val ivMyCommentAvatar = view.findViewById<ImageView>(R.id.ivMyCommentAvatar)

        val prefs = context?.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
        var currentUsername = prefs?.getString("profile_name", null)?.takeIf { it.isNotBlank() }
            ?: try { SupabaseClient.instance.auth.currentUserOrNull()?.email?.substringBefore("@") } catch (_: Exception) { null }
            ?: "Baker"
        var currentAvatarUrl = prefs?.getString("profile_image_uri", null)?.takeIf { it.isNotBlank() && it != "null" }

        fun tampilkanAvatarSaya(url: String?) {
            val source = url?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
            if (ivMyCommentAvatar != null && source != null) {
                ivMyCommentAvatar.visibility = View.VISIBLE
                ivMyCommentAvatar.scaleType = ImageView.ScaleType.CENTER_CROP
                ivMyCommentAvatar.imageTintList = null
                val localUri = try { Uri.parse(source) } catch (_: Exception) { null }
                ImageLoaderHelper.loadImage(
                    imageView = ivMyCommentAvatar,
                    source = source,
                    fallbackResId = R.drawable.bakery_mark,
                    localUri = localUri
                )
            } else {
                ivMyCommentAvatar?.visibility = View.GONE
            }
        }
        tampilkanAvatarSaya(currentAvatarUrl)

        adapter = KomentarAdapter(commentsList)
        rvComments?.layoutManager = LinearLayoutManager(context)
        rvComments?.adapter = adapter

        // Muat komentar dari Supabase & sinkronkan profil user aktif jika belum ada di cache lokal
        lifecycleScope.launch {
            try {
                if (currentAvatarUrl == null || currentUsername == "Baker") {
                    val uid = BakeryStorageManager.dapatkanUserId(context)
                    val userRow = try {
                        SupabaseClient.instance.from("users")
                            .select(Columns.list("username", "nama_lengkap", "foto_profil")) {
                                filter { eq("id", uid) }
                                limit(1)
                            }.decodeList<JsonObject>().firstOrNull()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) { null }

                    val dbUser = userRow?.get("username")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: userRow?.get("nama_lengkap")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    val dbFoto = userRow?.get("foto_profil")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                    val editor = prefs?.edit()
                    if (dbUser != null) {
                        currentUsername = dbUser
                        editor?.putString("profile_name", dbUser)
                    }
                    if (dbFoto != null) {
                        currentAvatarUrl = dbFoto
                        editor?.putString("profile_image_uri", dbFoto)
                        tampilkanAvatarSaya(dbFoto)
                    }
                    editor?.apply()
                }

                val listDariDb = BakeryStorageManager.muatKomentarDariSupabase(resepId, context)
                commentsList.clear()
                commentsList.addAll(listDariDb)
                adapter.notifyDataSetChanged()
                if (commentsList.isNotEmpty()) {
                    rvComments?.smoothScrollToPosition(commentsList.size - 1)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("KOMENTAR_SHEET", "Gagal muat komentar: ${e.message}")
            }
        }

        btnClose?.setOnClickListener {
            dismiss()
        }

        // Daftar kata-kata terlarang / tidak pantas (Bad Word Filter)
        val kataKasarList = listOf(
            "anjing", "babi", "bangsat", "kontol", "memek", "jembut", "pantek", "cuki", "judol", "burit", "anjir", "anjay", "judi online", "bapuki", "pemai",
            "bodoh", "tolol", "goblok", "idiot", "kampret", "bajingan", "asu", "pantat", "anjrit", "bjir", "hali", "halik", "cukimai",
            "jancok", "fuck", "shit", "bitch", "asshole", "perek", "lonte","jelek",
            "sialan", "setan", "iblis", "pepek", "titit", "itil", "peli",
        )

        fun validasiKomentar(teks: String): Pair<Boolean, String> {
            val trimmed = teks.trim()
            if (trimmed.length < 3) {
                return Pair(false, "Komentar terlalu pendek (minimal 3 karakter)!")
            }
            if (trimmed.length > 250) {
                return Pair(false, "Komentar terlalu panjang (maksimal 250 karakter)!")
            }

            // Normalisasi teks untuk deteksi bypass (misal: "a.n.j.i.n.g", "b@ngs@t")
            val normalized = trimmed.lowercase()
                .replace(Regex("[^a-zA-Z0-9]"), "")
                .replace("0", "o")
                .replace("1", "i")
                .replace("3", "e")
                .replace("4", "a")
                .replace("@", "a")

            for (kata in kataKasarList) {
                if (normalized.contains(kata) || trimmed.lowercase().split(Regex("\\s+")).contains(kata)) {
                    return Pair(false, "⚠️ Komentar mengandung kata tidak pantas! Harap gunakan bahasa yang sopan.")
                }
            }

            // Cek apakah komentar hanya berisi karakter berulang (spam)
            if (Regex("^(.)\\1{5,}$").matches(trimmed)) {
                return Pair(false, "Komentar terdeteksi sebagai spam berulang!")
            }

            return Pair(true, "")
        }

        fun sendComment() {
            val text = etComment?.text?.toString()?.trim().orEmpty()
            if (text.isEmpty()) {
                Toast.makeText(requireContext(), "Komentar tidak boleh kosong!", Toast.LENGTH_SHORT).show()
                return
            }

            val (isValid, errorMessage) = validasiKomentar(text)
            if (!isValid) {
                Toast.makeText(requireContext(), errorMessage, Toast.LENGTH_LONG).show()
                return
            }

            // Tambahkan langsung ke tampilan (optimistic UI) dengan username & avatar asli akun aktif
            val avatarColor = avatarColors[adapter.itemCount % avatarColors.size]
            val newComment = CommentItem(currentUsername, text, avatarColor, currentAvatarUrl)
            adapter.addComment(newComment)

            etComment?.text?.clear()
            rvComments?.smoothScrollToPosition(adapter.itemCount - 1)

            // Simpan ke Supabase secara asinkron menggunakan fungsi BakeryStorageManager.simpanKomentarKeSupabase
            val targetResepId = if (resepId > 0L) resepId else null
            BakeryStorageManager.simpanKomentarKeSupabase(
                resepId = targetResepId,
                isiKomentar = text,
                context = requireContext()
            ) { berhasil, errorMsg ->
                activity?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    if (berhasil) {
                        Toast.makeText(requireContext(), "Komentar berhasil dikirim!", Toast.LENGTH_SHORT).show()
                        lifecycleScope.launch {
                            try {
                                val updated = BakeryStorageManager.muatKomentarDariSupabase(resepId, context)
                                if (updated.isNotEmpty()) {
                                    commentsList.clear()
                                    commentsList.addAll(updated)
                                    adapter.notifyDataSetChanged()
                                    rvComments?.smoothScrollToPosition(commentsList.size - 1)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) { }
                        }
                    } else {
                        val pesan = errorMsg ?: "Kesalahan koneksi database"
                        Toast.makeText(requireContext(), "Gagal: $pesan", Toast.LENGTH_LONG).show()
                        android.util.Log.e("KOMENTAR_SHEET", "Gagal kirim komentar: $pesan")
                    }
                }
            }
        }

        btnSend?.setOnClickListener {
            sendComment()
        }

        etComment?.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendComment()
                true
            } else {
                false
            }
        }

        return view
    }
}