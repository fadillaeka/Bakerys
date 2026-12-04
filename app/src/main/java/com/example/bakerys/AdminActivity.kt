@file:OptIn(kotlinx.serialization.InternalSerializationApi::class)
package com.example.bakerys

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class AdminActivity : AppCompatActivity() {

    private lateinit var rvAdmin: RecyclerView
    private var pbLoadingAdmin: ProgressBar? = null
    private var overlayLoadingAdmin: View? = null
    private var tvEmptyAdmin: TextView? = null
    private var isActionInProgress = false
    private lateinit var btnTabKonten: MaterialButton
    private lateinit var btnTabUser: MaterialButton

    private val kontenList = mutableListOf<KontenModerasi>()
    private val userList = mutableListOf<UserModerasi>()
    private var currentTab = 0 // 0: Konten, 1: User

    private lateinit var kontenAdapter: KontenModerasiAdapter
    private lateinit var userAdapter: UserModerasiAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 1. CEK HAK AKSES ADMIN (Hanya akun belanjasapi & wapa)
        val sharedPref = getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
        val savedName = sharedPref.getString("profile_name", "") ?: ""
        val savedRole = sharedPref.getString("profile_role", "") ?: ""
        val isAdmin = sharedPref.getBoolean("is_admin", false) ||
                      savedRole.equals("admin", ignoreCase = true) ||
                      savedName.equals("belanjasapi", ignoreCase = true) ||
                      savedName.equals("wapa", ignoreCase = true)

        if (!isAdmin) {
            Toast.makeText(this, "⚠️ Akses ditolak: Hanya admin (belanjasapi & wapa) yang dapat mengakses Panel Moderator!", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        setContentView(R.layout.activity_admin)

        val btnBack = findViewById<ImageView>(R.id.btnBack)
        btnBack?.setOnClickListener {
            finish()
            overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
        }

        val btnRefresh = findViewById<ImageView>(R.id.btnRefreshAdmin)
        btnRefresh?.setOnClickListener {
            loadData()
        }

        btnTabKonten = findViewById(R.id.btnTabKonten)
        btnTabUser = findViewById(R.id.btnTabUser)
        rvAdmin = findViewById(R.id.rvAdmin)
        pbLoadingAdmin = findViewById(R.id.pbLoadingAdmin)
        overlayLoadingAdmin = findViewById(R.id.overlayLoadingAdmin)
        tvEmptyAdmin = findViewById(R.id.tvEmptyAdmin)

        rvAdmin.layoutManager = LinearLayoutManager(this)

        kontenAdapter = KontenModerasiAdapter(
            kontenList = kontenList,
            onContactClick = { konten ->
                tampilkanDialogHubungiPemilik(
                    namaLengkap = konten.ownerNamaLengkap,
                    username = konten.ownerUsername,
                    role = konten.ownerRole,
                    email = konten.ownerEmail,
                    konteks = "${konten.tipe}: ${konten.judul}"
                )
            },
            onHideClick = { konten ->
                if (isActionInProgress) return@KontenModerasiAdapter
                if (konten.tipe == "RESEP" && konten.rawId != null) {
                    val isHidden = konten.status == "hidden"
                    val newHiddenState = !isHidden
                    val newStatusStr = if (newHiddenState) "hidden" else "published"
                    setLoadingOverlay(true)
                    lifecycleScope.launch {
                        try {
                            val success = BakeryStorageManager.sembunyikanResepModerasi(konten.rawId, newHiddenState)
                            if (success) {
                                // Update state lokal langsung tanpa full re-fetch
                                val idx = kontenList.indexOfFirst { it.id == konten.id && it.tipe == konten.tipe }
                                if (idx >= 0) {
                                    kontenList[idx] = konten.copy(status = newStatusStr)
                                    kontenAdapter.notifyItemChanged(idx)
                                }
                                Toast.makeText(this@AdminActivity, if (newHiddenState) "Resep disembunyikan" else "Resep ditampilkan", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(this@AdminActivity, "Gagal mengubah status resep", Toast.LENGTH_SHORT).show()
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Toast.makeText(this@AdminActivity, "Gagal mengubah status resep", Toast.LENGTH_SHORT).show()
                        } finally {
                            setLoadingOverlay(false)
                        }
                    }
                }
            },
            onDeleteClick = { konten ->
                if (isActionInProgress) return@KontenModerasiAdapter
                val detailHapus = if (konten.tipe == "RESEP") {
                    "Yakin ingin menghapus RESEP \"${konten.judul}\"?\nSemua relasi terkait (bahan, langkah, suka, komentar, timer, favorit) juga akan dihapus permanen."
                } else {
                    "Yakin ingin menghapus ${konten.tipe}: \"${konten.judul}\"?"
                }
                AlertDialog.Builder(this)
                    .setTitle("Hapus Konten")
                    .setMessage(detailHapus)
                    .setPositiveButton("Hapus") { _, _ ->
                        if (isActionInProgress) return@setPositiveButton
                        // Tampilkan overlay loading yang memblokir interaksi list seketika
                        setLoadingOverlay(true)
                        lifecycleScope.launch {
                            try {
                                val success = BakeryStorageManager.hapusKontenModerasi(konten.tipe, konten.rawId)
                                if (success) {
                                    if (konten.tipe == "RESEP" && konten.rawId != null) {
                                        val resepRef = "Resep #${konten.rawId}"
                                        kontenList.removeAll {
                                            (it.id == konten.id && it.tipe == konten.tipe) ||
                                                (it.tipe == "KOMENTAR" && it.judul.contains(resepRef))
                                        }
                                        kontenAdapter.notifyDataSetChanged()
                                    } else {
                                        val idx = kontenList.indexOfFirst { it.id == konten.id && it.tipe == konten.tipe }
                                        if (idx >= 0) {
                                            kontenList.removeAt(idx)
                                            kontenAdapter.notifyItemRemoved(idx)
                                        }
                                    }
                                    updateEmptyState()

                                    // Sinkronkan penghapusan ke cache lokal Jelajah, Beranda, dan Disukai
                                    if (konten.tipe == "POSTINGAN") {
                                        RecipeRepository.hapusPostingan(konten.rawId?.toInt() ?: 0, konten.judul)
                                    } else if (konten.tipe == "RESEP") {
                                        RecipeRepository.hapusResepBerandaDariCache(konten.rawId, konten.judul)
                                        DisukaiFragment.daftarResepDisukai.removeAll {
                                            (konten.rawId != null && it.id == konten.rawId) ||
                                                it.judul.equals(konten.judul, ignoreCase = true)
                                        }
                                        BakeryStorageManager.simpanDaftarDisukai(this@AdminActivity, DisukaiFragment.daftarResepDisukai)
                                    }
                                    Toast.makeText(this@AdminActivity, "Konten & data terkait berhasil dihapus", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(this@AdminActivity, "Gagal menghapus konten", Toast.LENGTH_SHORT).show()
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Toast.makeText(this@AdminActivity, "Gagal menghapus konten", Toast.LENGTH_SHORT).show()
                            } finally {
                                setLoadingOverlay(false)
                            }
                        }
                    }
                    .setNegativeButton("Batal", null)
                    .show()
            }
        )

        val currentAdminId = BakeryStorageManager.dapatkanUserId(this)
        userAdapter = UserModerasiAdapter(
            userList = userList,
            onContactClick = { user ->
                tampilkanDialogHubungiPemilik(
                    namaLengkap = user.namaLengkap,
                    username = user.username,
                    role = user.role,
                    email = user.email,
                    konteks = "Manajemen Akun Pengguna"
                )
            },
            onBlockClick = { user ->
                if (isActionInProgress) return@UserModerasiAdapter
                val isProtectedAdmin = user.id == currentAdminId ||
                    user.role.equals("admin", ignoreCase = true) ||
                    user.username.equals("belanjasapi", ignoreCase = true) ||
                    user.username.equals("wapa", ignoreCase = true)
                if (isProtectedAdmin) {
                    Toast.makeText(this, "Akun admin tidak dapat diblokir dari panel ini.", Toast.LENGTH_SHORT).show()
                    return@UserModerasiAdapter
                }
                val isBlocked = user.role.equals("blocked", ignoreCase = true) || user.role.equals("nonaktif", ignoreCase = true)
                val newBlockState = !isBlocked
                val actionName = if (newBlockState) "menonaktifkan / memblokir" else "mengaktifkan kembali"
                AlertDialog.Builder(this)
                    .setTitle("Manajemen User")
                    .setMessage("Yakin ingin $actionName user ${user.username.ifEmpty { user.namaLengkap ?: user.id }}?")
                    .setPositiveButton("Ya") { _, _ ->
                        if (isActionInProgress) return@setPositiveButton
                        setLoadingOverlay(true)
                        lifecycleScope.launch {
                            try {
                                val success = BakeryStorageManager.ubahStatusBlokirUser(user.id, newBlockState)
                                if (success) {
                                    val idx = userList.indexOfFirst { it.id == user.id }
                                    if (idx >= 0) {
                                        userList[idx] = user.copy(role = if (newBlockState) "blocked" else "user")
                                        userAdapter.notifyItemChanged(idx)
                                    }
                                    Toast.makeText(this@AdminActivity, "Status user berhasil diperbarui", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(this@AdminActivity, "Gagal memperbarui status user", Toast.LENGTH_SHORT).show()
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Toast.makeText(this@AdminActivity, "Gagal memperbarui status user", Toast.LENGTH_SHORT).show()
                            } finally {
                                setLoadingOverlay(false)
                            }
                        }
                    }
                    .setNegativeButton("Batal", null)
                    .show()
            },
            onDeleteClick = { user ->
                if (isActionInProgress) return@UserModerasiAdapter
                val isProtectedAdmin = user.id == currentAdminId ||
                    user.role.equals("admin", ignoreCase = true) ||
                    user.username.equals("belanjasapi", ignoreCase = true) ||
                    user.username.equals("wapa", ignoreCase = true)
                if (isProtectedAdmin) {
                    Toast.makeText(this, "Akun admin tidak dapat dihapus.", Toast.LENGTH_SHORT).show()
                    return@UserModerasiAdapter
                }
                val labelUser = user.username.ifEmpty { user.namaLengkap ?: user.email.ifEmpty { user.id } }
                AlertDialog.Builder(this)
                    .setTitle("Hapus Akun User")
                    .setMessage("Yakin ingin menghapus akun \"$labelUser\" secara permanen dari tabel users? Seluruh resep, komentar, postingan, dan data terkait user ini juga akan dihapus.")
                    .setPositiveButton("Hapus Permanen") { _, _ ->
                        if (isActionInProgress) return@setPositiveButton
                        setLoadingOverlay(true)
                        lifecycleScope.launch {
                            try {
                                val success = BakeryStorageManager.hapusUserModerasi(user.id)
                                if (success) {
                                    val idx = userList.indexOfFirst { it.id == user.id }
                                    if (idx >= 0) {
                                        userList.removeAt(idx)
                                        userAdapter.notifyItemRemoved(idx)
                                    }
                                    // Bersihkan konten milik user dari tab konten agar tetap sinkron
                                    kontenList.removeAll { it.userId == user.id }
                                    kontenAdapter.notifyDataSetChanged()
                                    updateEmptyState()
                                    Toast.makeText(this@AdminActivity, "User $labelUser dan seluruh datanya berhasil dihapus", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(this@AdminActivity, "Gagal menghapus user dari database", Toast.LENGTH_SHORT).show()
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Toast.makeText(this@AdminActivity, "Gagal menghapus user", Toast.LENGTH_SHORT).show()
                            } finally {
                                setLoadingOverlay(false)
                            }
                        }
                    }
                    .setNegativeButton("Batal", null)
                    .show()
            }
        )

        btnTabKonten.setOnClickListener {
            currentTab = 0
            updateTabUI()
            rvAdmin.adapter = kontenAdapter
            if (kontenList.isEmpty()) {
                loadData()
            } else {
                updateEmptyState()
            }
        }

        btnTabUser.setOnClickListener {
            currentTab = 1
            updateTabUI()
            rvAdmin.adapter = userAdapter
            if (userList.isEmpty()) {
                loadData()
            } else {
                updateEmptyState()
            }
        }

        rvAdmin.adapter = kontenAdapter
        loadData()
    }

    private fun updateTabUI() {
        if (currentTab == 0) {
            btnTabKonten.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#802C3E"))
            btnTabKonten.setTextColor(Color.WHITE)
            btnTabUser.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EED5CE"))
            btnTabUser.setTextColor(Color.parseColor("#802C3E"))
        } else {
            btnTabUser.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#802C3E"))
            btnTabUser.setTextColor(Color.WHITE)
            btnTabKonten.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EED5CE"))
            btnTabKonten.setTextColor(Color.parseColor("#802C3E"))
        }
    }

    private fun setLoadingOverlay(active: Boolean) {
        isActionInProgress = active
        overlayLoadingAdmin?.visibility = if (active) View.VISIBLE else View.GONE
    }

    private fun loadData() {
        pbLoadingAdmin?.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                if (currentTab == 0) {
                    val list = BakeryStorageManager.ambilSemuaKontenModerasi()
                    kontenList.clear()
                    kontenList.addAll(list)
                    kontenAdapter.notifyDataSetChanged()
                } else {
                    val list = BakeryStorageManager.ambilSemuaUserModerasi()
                    userList.clear()
                    userList.addAll(list)
                    userAdapter.notifyDataSetChanged()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                Toast.makeText(this@AdminActivity, "Gagal memuat data moderator", Toast.LENGTH_SHORT).show()
            } finally {
                pbLoadingAdmin?.visibility = View.GONE
                updateEmptyState()
            }
        }
    }

    private fun updateEmptyState() {
        val isEmpty = if (currentTab == 0) kontenList.isEmpty() else userList.isEmpty()
        if (isEmpty) {
            tvEmptyAdmin?.visibility = View.VISIBLE
            rvAdmin?.visibility = View.GONE
        } else {
            tvEmptyAdmin?.visibility = View.GONE
            rvAdmin?.visibility = View.VISIBLE
        }
    }

    private fun tampilkanDialogHubungiPemilik(
        namaLengkap: String?,
        username: String?,
        role: String?,
        email: String?,
        konteks: String
    ) {
        val namaDisplay = namaLengkap?.takeIf { it.isNotBlank() } ?: "-"
        val usernameDisplay = username?.takeIf { it.isNotBlank() }?.let { "@$it" } ?: "-"
        val roleDisplay = role?.takeIf { it.isNotBlank() } ?: "-"
        val emailClean = email?.trim().orEmpty()
        val emailDisplay = emailClean.ifEmpty { "Tidak tersedia" }

        val message = buildString {
            appendLine("Konteks: $konteks")
            appendLine("Nama Lengkap: $namaDisplay")
            appendLine("Username: $usernameDisplay")
            appendLine("Role: $roleDisplay")
            append("Email: $emailDisplay")
            if (emailClean.isEmpty()) {
                append("\n\n⚠️ Data kontak (email) pemilik konten kosong atau tidak tersedia.")
            }
        }

        val builder = AlertDialog.Builder(this)
            .setTitle("Info & Kontak Pemilik")
            .setMessage(message)

        if (emailClean.isNotEmpty()) {
            builder.setPositiveButton("Kirim Email") { _, _ ->
                try {
                    val intent = Intent(Intent.ACTION_SENDTO).apply {
                        data = Uri.parse("mailto:$emailClean")
                        putExtra(Intent.EXTRA_SUBJECT, "Baker's Moderasi - $konteks")
                    }
                    startActivity(Intent.createChooser(intent, "Hubungi via Email"))
                } catch (e: Exception) {
                    salinEmailKeClipboard(emailClean)
                    Toast.makeText(
                        this,
                        "Aplikasi email tidak tersedia. Email $emailClean disalin ke clipboard.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            builder.setNeutralButton("Salin Email") { _, _ ->
                salinEmailKeClipboard(emailClean)
                Toast.makeText(this, "Email $emailClean disalin ke clipboard", Toast.LENGTH_SHORT).show()
            }
            builder.setNegativeButton("Tutup", null)
        } else {
            builder.setPositiveButton("Tutup", null)
        }

        builder.show()
    }

    private fun salinEmailKeClipboard(email: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("Email Pemilik Konten", email))
    }

    override fun onBackPressed() {
        super.onBackPressed()
        overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
    }

    class KontenModerasiAdapter(
        private val kontenList: List<KontenModerasi>,
        private val onContactClick: (KontenModerasi) -> Unit,
        private val onHideClick: (KontenModerasi) -> Unit,
        private val onDeleteClick: (KontenModerasi) -> Unit
    ) : RecyclerView.Adapter<KontenModerasiAdapter.ViewHolder>() {

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvTipeKonten: TextView = view.findViewById(R.id.tvTipeKonten)
            val tvStatusKonten: TextView = view.findViewById(R.id.tvStatusKonten)
            val tvJudulKonten: TextView = view.findViewById(R.id.tvJudulKonten)
            val tvDeskripsiKonten: TextView = view.findViewById(R.id.tvDeskripsiKonten)
            val tvPemilikKonten: TextView = view.findViewById(R.id.tvPemilikKonten)
            val btnHubungiPemilik: MaterialButton = view.findViewById(R.id.btnHubungiPemilik)
            val btnSembunyikanKonten: MaterialButton = view.findViewById(R.id.btnSembunyikanKonten)
            val btnHapusKonten: MaterialButton = view.findViewById(R.id.btnHapusKonten)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_admin_content, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val konten = kontenList[position]
            holder.tvTipeKonten.text = konten.tipe
            holder.tvJudulKonten.text = konten.judul
            holder.tvDeskripsiKonten.text = konten.deskripsi
            holder.tvStatusKonten.text = konten.status

            val pemilikLabel = buildString {
                val nama = konten.ownerNamaLengkap?.takeIf { it.isNotBlank() }
                val uname = konten.ownerUsername?.takeIf { it.isNotBlank() }
                when {
                    nama != null && uname != null -> append("$nama (@$uname)")
                    nama != null -> append(nama)
                    uname != null -> append("@$uname")
                    else -> append("Tidak diketahui")
                }
                if (!konten.ownerRole.isNullOrBlank()) {
                    append(" • ${konten.ownerRole}")
                }
            }
            holder.tvPemilikKonten.text = "Pemilik: $pemilikLabel"

            if (konten.tipe == "RESEP") {
                holder.btnSembunyikanKonten.visibility = View.VISIBLE
                if (konten.status == "hidden") {
                    holder.btnSembunyikanKonten.text = "Tampilkan"
                    holder.tvStatusKonten.setTextColor(Color.parseColor("#FF9800"))
                } else {
                    holder.btnSembunyikanKonten.text = "Sembunyikan"
                    holder.tvStatusKonten.setTextColor(Color.parseColor("#4CAF50"))
                }
            } else {
                holder.btnSembunyikanKonten.visibility = View.GONE
                holder.tvStatusKonten.setTextColor(Color.parseColor("#4CAF50"))
            }

            holder.btnHubungiPemilik.setOnClickListener { onContactClick(konten) }
            holder.btnSembunyikanKonten.setOnClickListener { onHideClick(konten) }
            holder.btnHapusKonten.setOnClickListener { onDeleteClick(konten) }
        }

        override fun getItemCount(): Int = kontenList.size
    }

    class UserModerasiAdapter(
        private val userList: List<UserModerasi>,
        private val onContactClick: (UserModerasi) -> Unit,
        private val onBlockClick: (UserModerasi) -> Unit,
        private val onDeleteClick: (UserModerasi) -> Unit
    ) : RecyclerView.Adapter<UserModerasiAdapter.ViewHolder>() {

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val ivFotoUser: ImageView = view.findViewById(R.id.ivFotoUser)
            val tvUsername: TextView = view.findViewById(R.id.tvUsername)
            val tvEmailUser: TextView = view.findViewById(R.id.tvEmailUser)
            val tvRoleUser: TextView = view.findViewById(R.id.tvRoleUser)
            val btnHubungiUser: MaterialButton = view.findViewById(R.id.btnHubungiUser)
            val btnBlokirUser: MaterialButton = view.findViewById(R.id.btnBlokirUser)
            val btnHapusUser: MaterialButton = view.findViewById(R.id.btnHapusUser)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_admin_user, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val user = userList[position]
            val displayName = when {
                !user.namaLengkap.isNullOrBlank() && user.username.isNotBlank() ->
                    "${user.namaLengkap} (@${user.username})"
                !user.namaLengkap.isNullOrBlank() -> user.namaLengkap
                user.username.isNotBlank() -> user.username
                else -> "Tanpa Nama"
            }
            holder.tvUsername.text = displayName
            holder.tvEmailUser.text = user.email.ifBlank { "Email tidak tersedia" }
            holder.tvRoleUser.text = "Role: ${user.role}"

            if (user.role.equals("blocked", ignoreCase = true) || user.role.equals("nonaktif", ignoreCase = true)) {
                holder.btnBlokirUser.text = "Aktifkan"
                holder.btnBlokirUser.setTextColor(Color.parseColor("#4CAF50"))
                holder.tvRoleUser.setTextColor(Color.parseColor("#E53935"))
            } else {
                holder.btnBlokirUser.text = "Blokir"
                holder.btnBlokirUser.setTextColor(Color.parseColor("#FF9800"))
                holder.tvRoleUser.setTextColor(Color.parseColor("#3E2723"))
            }

            val foto = user.fotoProfil
            if (!foto.isNullOrEmpty()) {
                try {
                    holder.ivFotoUser.setImageURI(Uri.parse(foto))
                } catch (e: Exception) {
                    holder.ivFotoUser.setImageResource(R.drawable.bakery_mark)
                }
            } else {
                holder.ivFotoUser.setImageResource(R.drawable.bakery_mark)
            }

            holder.btnHubungiUser.setOnClickListener { onContactClick(user) }
            holder.btnBlokirUser.setOnClickListener { onBlockClick(user) }
            holder.btnHapusUser.setOnClickListener { onDeleteClick(user) }
        }

        override fun getItemCount(): Int = userList.size
    }
}
