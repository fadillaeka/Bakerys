@file:OptIn(kotlinx.serialization.InternalSerializationApi::class)
package com.example.bakerys

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.bakerys.databinding.ActivityDetailResepBinding
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

class DetailResepActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDetailResepBinding
    private var currentResepId: Long = -1L
    private var currentJudul: String = ""
    private var currentTentang: String = ""
    private var currentFotoUrl: String? = null
    private var currentGambarRes: Int = 0
    private var currentWaktuText: String = ""
    private var isLiked: Boolean = false
    private var likeCount: Int = 0
    private var isLikeRequestInFlight = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDetailResepBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val judul = intent.getStringExtra("EXTRA_JUDUL") ?: ""
        val gambar = intent.getIntExtra("EXTRA_GAMBAR", 0)
        val fotoUrl = intent.getStringExtra("EXTRA_FOTO_URL")
        val waktu = intent.getStringExtra("EXTRA_WAKTU") ?: ""
        val tentang = intent.getStringExtra("EXTRA_TENTANG") ?: ""
        val resepId = intent.getLongExtra(
            "EXTRA_RESEP_ID",
            if (judul.equals("Dubai Chewy Cookies", ignoreCase = true)) 1L else -1L
        )

        currentJudul = judul
        currentGambarRes = gambar
        currentFotoUrl = fotoUrl
        currentWaktuText = waktu
        currentTentang = tentang
        currentResepId = resepId

        binding.tvDetailTitle.text = judul
        tampilkanWaktu(waktu)
        tampilkanTentang(tentang)
        tampilkanBahanPengganti("")

        // Pasang foto asli resep dari draft/Supabase jika ada (URL, Base64 Data URI, atau file/content URI)
        val fallbackResId = if (gambar != 0 && gambar != R.drawable.dubai) {
            gambar
        } else {
            dapatkanGambarResepSesuai(judul, gambar)
        }
        ImageLoaderHelper.loadImage(
            imageView = binding.ivDetailThumb,
            source = fotoUrl,
            fallbackResId = fallbackResId
        )

        // Animasi Foto Resep
        if (judul.contains("Dubai", ignoreCase = true)) {
            val animImg = if (gambar != 0) gambar else R.drawable.dubai
            animasiKueBerputarNongol(animImg, judul)
        } else {
            binding.ivDetailThumb.post {
                jalankanPunchZoomFoto()
            }
        }

        binding.ivDetailThumb.setOnClickListener {
            jalankanPunchZoomFoto()
        }

        // Kosongkan bahan & langkah awal agar tidak pernah membocorkan data dummy Cheesecake
        setupEmptyIngredientsView()
        tampilkanDaftarLangkah(emptyList())

        // Jika resep berasal dari database (resepId > 0), prioritaskan muat data aktual dari Supabase.
        // Jika bukan dari database (katalog statis lokal), muat preset katalog yang sesuai judul persis.
        if (resepId > 0) {
            muatDataLengkapDariSupabase(resepId, judul)
        } else {
            if (!muatPresetKatalogJikaCocok(judul)) {
                setupEmptyIngredientsView()
                tampilkanDaftarLangkah(emptyList())
            }
        }

        setupLikeButton()
        muatStatusLike()
        setupBottomNavigation()

        binding.btnSetAlarm.setOnClickListener {
            val targetTimerResepId = if (currentResepId > 0) currentResepId else 1L
            TimerDialog.newInstance(targetTimerResepId).show(supportFragmentManager, "TimerDialog")
        }

        binding.btnLihatKomentar.setOnClickListener {
            val targetCommentResepId = if (currentResepId > 0) currentResepId else 1L
            KomentarBottomSheet(mutableListOf(), targetCommentResepId)
                .show(supportFragmentManager, "KomentarBottomSheet")
        }
    }

    private fun tampilkanWaktu(waktu: String) {
        val cleaned = waktu.trim()
        val hasContent = cleaned.isNotEmpty() && cleaned != "⏱️" && cleaned != "⏱"
        if (hasContent) {
            binding.tvWaktuMemasak.text = if (cleaned.startsWith("⏱")) cleaned else "⏱️ $cleaned"
            binding.cardWaktuMemasak.visibility = View.VISIBLE
        } else {
            binding.tvWaktuMemasak.text = ""
            binding.cardWaktuMemasak.visibility = View.GONE
        }
    }

    private fun tampilkanTentang(tentang: String?) {
        val cleaned = tentang?.trim().orEmpty()
        if (cleaned.isNotEmpty()) {
            binding.tvTentangResep.text = cleaned
            binding.tvLabelTentangResep.visibility = View.VISIBLE
            binding.tvTentangResep.visibility = View.VISIBLE
        } else {
            binding.tvTentangResep.text = ""
            binding.tvLabelTentangResep.visibility = View.GONE
            binding.tvTentangResep.visibility = View.GONE
        }
    }

    private fun tampilkanBahanPengganti(teks: String?) {
        val cleaned = teks?.trim().orEmpty()
        if (cleaned.isNotEmpty()) {
            binding.tvBahanPengganti.text = cleaned
            binding.cardLabelBahanPengganti.visibility = View.VISIBLE
            binding.cardBahanPengganti.visibility = View.VISIBLE
        } else {
            binding.tvBahanPengganti.text = ""
            binding.cardLabelBahanPengganti.visibility = View.GONE
            binding.cardBahanPengganti.visibility = View.GONE
        }
    }

    private fun setupEmptyIngredientsView() {
        binding.btnTabBahanUtama.setOnClickListener {
            setActiveTab(binding.btnTabBahanUtama, binding.btnTabTakaranSendok, binding.btnTabTakaranGram)
            binding.tvBahanKiri.text = "Belum ada data bahan."
            binding.tvBahanKanan.text = ""
        }
        binding.btnTabTakaranSendok.setOnClickListener {
            setActiveTab(binding.btnTabTakaranSendok, binding.btnTabBahanUtama, binding.btnTabTakaranGram)
            binding.tvBahanKiri.text = "Belum ada data takaran sendok."
            binding.tvBahanKanan.text = ""
        }
        binding.btnTabTakaranGram.setOnClickListener {
            setActiveTab(binding.btnTabTakaranGram, binding.btnTabBahanUtama, binding.btnTabTakaranSendok)
            binding.tvBahanKiri.text = "Belum ada data takaran gram."
            binding.tvBahanKanan.text = ""
        }
        binding.btnTabBahanUtama.performClick()
    }

    private fun tampilkanDaftarLangkah(langkahList: List<String>) {
        val validSteps = langkahList.map { it.trim() }.filter { it.isNotEmpty() }
        val container = binding.containerLangkahMemasak
        container.removeAllViews()

        if (validSteps.isEmpty()) {
            binding.tvLangkahKosong.visibility = View.VISIBLE
            return
        }

        binding.tvLangkahKosong.visibility = View.GONE
        val inflater = LayoutInflater.from(this)
        for ((index, instruksi) in validSteps.withIndex()) {
            val itemView = inflater.inflate(R.layout.item_langkah_bubble, container, false)
            val tvNomor = itemView.findViewById<TextView>(R.id.tvNomorLangkah)
            val tvInstruksi = itemView.findViewById<TextView>(R.id.tvInstruksiLangkah)
            tvNomor.text = "${index + 1}"
            tvInstruksi.text = instruksi
            container.addView(itemView)
        }
    }

    // =========================================================================
    // MUAT DATA RESEP AKTUAL DARI SUPABASE (resep, bahan_resep, langkah_resep)
    // =========================================================================
    private fun muatDataLengkapDariSupabase(resepId: Long, fallbackJudul: String) {
        lifecycleScope.launch {
            try {
                coroutineScope {
                    val detailDeferred = async { BakeryStorageManager.ambilDetailResepDariSupabase(resepId) }
                    val bahanDeferred = async { BakeryStorageManager.ambilBahanResep(resepId) }
                    val langkahDeferred = async { BakeryStorageManager.ambilLangkahResep(resepId) }

                    val detailPair = detailDeferred.await()
                    val listBahanDb = bahanDeferred.await()
                    val listLangkahDb = langkahDeferred.await()

                    val resepRow = detailPair?.first
                    val authorName = detailPair?.second

                    if (resepRow != null) {
                        if (resepRow.judul.isNotBlank()) {
                            currentJudul = resepRow.judul
                            binding.tvDetailTitle.text = resepRow.judul
                        }

                        if (!resepRow.gambar.isNullOrBlank()) {
                            currentFotoUrl = resepRow.gambar
                            val fbRes = if (currentGambarRes != 0 && currentGambarRes != R.drawable.dubai) {
                                currentGambarRes
                            } else {
                                dapatkanGambarResepSesuai(currentJudul, currentGambarRes)
                            }
                            ImageLoaderHelper.loadImage(
                                imageView = binding.ivDetailThumb,
                                source = resepRow.gambar,
                                fallbackResId = fbRes
                            )
                        }

                        if (!authorName.isNullOrBlank()) {
                            binding.tvAuthor.text = "Oleh $authorName"
                            binding.tvAuthor.visibility = View.VISIBLE
                        } else {
                            binding.tvAuthor.visibility = View.GONE
                        }

                        val waktuDb = resepRow.waktu_panggang
                        val porsiDb = resepRow.porsi?.trim().orEmpty()
                        if (waktuDb != null && waktuDb > 0) {
                            val porsiSuffix = if (porsiDb.isNotEmpty()) " • $porsiDb" else ""
                            tampilkanWaktu("⏱️ ${waktuDb} Menit$porsiSuffix")
                        } else if (porsiDb.isNotEmpty()) {
                            tampilkanWaktu(porsiDb)
                        } else if (currentWaktuText.isBlank()) {
                            tampilkanWaktu("")
                        }

                        // Deskripsi aktual dari database: jika kosong/null maka section Tentang Resep disembunyikan
                        val descDb = resepRow.deskripsi?.trim().orEmpty()
                        currentTentang = descDb
                        tampilkanTentang(descDb)
                    }

                    // 1. Bahan: prioritas tabel bahan_resep, lalu kolom resep (bahan_utama/takaran/bahan_pengganti)
                    var usedPreset = false
                    if (listBahanDb.isNotEmpty()) {
                        tampilkanBahanSupabase(listBahanDb)
                    } else if (resepRow != null && !resepRow.bahan_utama.isNullOrBlank()) {
                        val parsedBahan = parseBahanDariKolomResep(resepRow)
                        tampilkanBahanSupabase(parsedBahan)
                    } else if ((resepRow == null || isBuiltInCatalogTitle(fallbackJudul)) && muatPresetKatalogJikaCocok(fallbackJudul)) {
                        usedPreset = true
                    } else {
                        setupEmptyIngredientsView()
                        tampilkanBahanPengganti("")
                    }

                    // 2. Langkah memasak: prioritas tabel langkah_resep, lalu kolom resep.langkah_memasak
                    if (listLangkahDb.isNotEmpty()) {
                        val instruksiList = listLangkahDb
                            .sortedBy { it.nomor_langkah }
                            .map { it.instruksi.trim() }
                            .filter { it.isNotEmpty() }
                        tampilkanDaftarLangkah(instruksiList)
                    } else if (resepRow != null && !resepRow.langkah_memasak.isNullOrBlank()) {
                        val lines = resepRow.langkah_memasak.lines()
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                        tampilkanDaftarLangkah(lines)
                    } else if (!usedPreset && isBuiltInCatalogTitle(fallbackJudul)) {
                        // Jika katalog bawaan belum memiliki langkah_resep di DB, tampilkan preset katalognya
                        muatPresetKatalogJikaCocok(fallbackJudul)
                    } else if (!usedPreset) {
                        tampilkanDaftarLangkah(emptyList())
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("DETAIL_RESEP", "Gagal memuat detail lengkap dari Supabase: ${e.message}")
            }
        }
    }

    private fun parseBahanDariKolomResep(resep: ResepSupabase): List<BahanResep> {
        val result = mutableListOf<BahanResep>()
        val barisBahan = resep.bahan_utama.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
        val barisSendok = resep.takaran_sendok.orEmpty().lines().map { it.trim() }
        val barisGram = resep.takaran_gram.orEmpty().lines().map { it.trim() }

        for (i in barisBahan.indices) {
            result.add(
                BahanResep(
                    resep_id = resep.id ?: 0L,
                    nama_bahan = barisBahan[i],
                    takaran_sendok = barisSendok.getOrNull(i)?.ifBlank { null },
                    takaran_gram = barisGram.getOrNull(i)?.ifBlank { null },
                    tipe_bahan = "utama"
                )
            )
        }

        val pengganti = resep.bahan_pengganti.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
        for (p in pengganti) {
            result.add(
                BahanResep(
                    resep_id = resep.id ?: 0L,
                    nama_bahan = p,
                    tipe_bahan = "pengganti"
                )
            )
        }
        return result
    }

    private fun isBuiltInCatalogTitle(judul: String): Boolean {
        val normalized = judul.trim().lowercase()
        val builtInTitles = setOf(
            "dubai chewy cookies",
            "no-bake pumpkin cheesecake bars",
            "cheesecake bars",
            "caramel apple magic fridge cake",
            "san francisco sourdough",
            "country loaf sourdough",
            "borodinsky bread",
            "baguette sourdough",
            "plain sourdough",
            "walnut & raisin bread",
            "chocolate lava cakes",
            "rainbow cake",
            "fudgy brownies",
            "classic cookies",
            "kue kering nastar klasik",
            "butter cookies",
            "kastengel keju spesial",
            "classic lidah kucing",
            "kue kuping gajah renyah"
        )
        return normalized in builtInTitles
    }

    private fun muatPresetKatalogJikaCocok(judul: String): Boolean {
        val j = judul.trim()
        return when {
            j.equals("Dubai Chewy Cookies", ignoreCase = true) -> { muatResepDubaiCookies(); true }
            j.equals("Caramel Apple Magic Fridge Cake", ignoreCase = true) -> { muatResepCaramelApple(); true }
            j.equals("San Francisco Sourdough", ignoreCase = true) ||
                j.equals("Country Loaf Sourdough", ignoreCase = true) ||
                j.equals("Borodinsky Bread", ignoreCase = true) ||
                j.equals("Baguette Sourdough", ignoreCase = true) ||
                j.equals("Plain Sourdough", ignoreCase = true) ||
                j.equals("Walnut & Raisin Bread", ignoreCase = true) -> { muatResepSourdough(); true }
            j.equals("Chocolate Lava Cakes", ignoreCase = true) -> { muatResepLavaCake(); true }
            j.equals("Rainbow Cake", ignoreCase = true) -> { muatResepRainbowCake(); true }
            j.equals("Fudgy Brownies", ignoreCase = true) -> { muatResepFudgyBrownies(); true }
            j.equals("Classic Cookies", ignoreCase = true) ||
                j.equals("Kue Kering Nastar Klasik", ignoreCase = true) ||
                j.equals("Butter Cookies", ignoreCase = true) ||
                j.equals("Kastengel Keju Spesial", ignoreCase = true) ||
                j.equals("Classic Lidah Kucing", ignoreCase = true) ||
                j.equals("Kue Kuping Gajah Renyah", ignoreCase = true) -> { muatResepCookies(); true }
            j.equals("Cheesecake Bars", ignoreCase = true) ||
                j.equals("No-Bake Pumpkin Cheesecake Bars", ignoreCase = true) -> { muatResepCheesecake(); true }
            else -> false
        }
    }

    // =========================================================================
    // FITUR LIKE DI HALAMAN DETAIL RESEP (SINKRON SUKA & RESEP_DISUKAI)
    // =========================================================================
    private fun setupLikeButton() {
        updateLikeUI()
        binding.btnLikeDetail.setOnClickListener {
            if (isLikeRequestInFlight) return@setOnClickListener

            // Animasi membal
            binding.ivLikeDetail.animate()
                .scaleX(1.25f)
                .scaleY(1.25f)
                .setDuration(110)
                .withEndAction {
                    binding.ivLikeDetail.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
                }
                .start()

            val prevLiked = isLiked
            val prevCount = likeCount
            val nextLiked = !prevLiked
            val nextCount = if (nextLiked) prevCount + 1 else (prevCount - 1).coerceAtLeast(0)

            isLiked = nextLiked
            likeCount = nextCount
            updateLikeUI()

            isLikeRequestInFlight = true
            lifecycleScope.launch {
                try {
                    val resolvedId = if (currentResepId > 0) {
                        currentResepId
                    } else {
                        BakeryStorageManager.cariAtauBuatResep(
                            judul = currentJudul,
                            deskripsi = currentTentang,
                            gambarUrl = currentFotoUrl,
                            context = this@DetailResepActivity
                        )?.also { currentResepId = it }
                    }

                    if (resolvedId == null || resolvedId <= 0L) {
                        syncLocalDisukaiCache(null, nextLiked, nextCount)
                        Toast.makeText(
                            this@DetailResepActivity,
                            "Gagal menyinkronkan like ke server, perubahan disimpan sementara.",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@launch
                    }

                    // Sinkronkan cache lokal DisukaiFragment & ResepAdapter
                    syncLocalDisukaiCache(resolvedId, nextLiked, nextCount)

                    val result = BakeryStorageManager.toggleSukaResep(
                        context = this@DetailResepActivity,
                        resepId = resolvedId,
                        isLiked = nextLiked
                    )

                    result.onSuccess { serverCount ->
                        // Pastikan angka like aktual tidak pernah turun ke 0 saat user baru saja me-like
                        likeCount = if (nextLiked && serverCount <= 0) 1 else serverCount
                        updateLikeUI()
                        syncLocalDisukaiCache(resolvedId, nextLiked, likeCount)
                    }.onFailure { err ->
                        Log.e("DETAIL_LIKE", "Gagal sinkron like: ${err.message}")
                        Toast.makeText(
                            this@DetailResepActivity,
                            "Gagal menyinkronkan like ke server, perubahan disimpan sementara.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                } catch (e: CancellationException) {
                    throw e
                } finally {
                    isLikeRequestInFlight = false
                }
            }
        }
    }

    private fun muatStatusLike() {
        val localMatch = DisukaiFragment.daftarResepDisukai.any {
            (currentResepId > 0 && it.id == currentResepId) || it.judul.equals(currentJudul, ignoreCase = true)
        }
        val cacheMatch = RecipeRepository.berandaResepCache.find {
            (currentResepId > 0 && it.id == currentResepId) || it.judul.equals(currentJudul, ignoreCase = true)
        }
        isLiked = localMatch || (cacheMatch?.isFavorite == true)
        likeCount = cacheMatch?.likeCount ?: if (isLiked) 1 else 0
        updateLikeUI()

        if (currentResepId <= 0) return

        lifecycleScope.launch {
            try {
                val summary = BakeryStorageManager.ambilRingkasanSukaResep(
                    this@DetailResepActivity,
                    listOf(currentResepId)
                )
                val pair = summary[currentResepId]
                if (pair != null) {
                    likeCount = pair.first
                    isLiked = pair.second
                    updateLikeUI()
                    syncLocalDisukaiCache(currentResepId, isLiked, likeCount)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("DETAIL_LIKE", "Gagal muat status like: ${e.message}")
            }
        }
    }

    private fun syncLocalDisukaiCache(resepId: Long?, liked: Boolean, count: Int) {
        val model = ResepModel(
            id = resepId?.takeIf { it > 0L },
            judul = currentJudul,
            deskripsi = currentWaktuText.ifBlank { currentTentang },
            gambar = if (currentFotoUrl.isNullOrEmpty()) {
                if (currentGambarRes != 0) currentGambarRes else dapatkanGambarResepSesuai(currentJudul)
            } else null,
            imageUri = currentFotoUrl?.let { Uri.parse(it) },
            fotoUrl = currentFotoUrl,
            isFavorite = liked,
            isDisukai = liked,
            tentang = currentTentang,
            likeCount = count
        )

        if (liked) {
            val existingIdx = DisukaiFragment.daftarResepDisukai.indexOfFirst {
                (resepId != null && resepId > 0L && it.id == resepId) || it.judul.equals(currentJudul, ignoreCase = true)
            }
            if (existingIdx >= 0) {
                DisukaiFragment.daftarResepDisukai[existingIdx] = DisukaiFragment.daftarResepDisukai[existingIdx].copy(
                    id = resepId?.takeIf { it > 0L } ?: DisukaiFragment.daftarResepDisukai[existingIdx].id,
                    isFavorite = true,
                    isDisukai = true,
                    likeCount = count
                )
            } else {
                DisukaiFragment.daftarResepDisukai.add(0, model)
            }
        } else {
            DisukaiFragment.daftarResepDisukai.removeAll {
                (resepId != null && resepId > 0L && it.id == resepId) || it.judul.equals(currentJudul, ignoreCase = true)
            }
        }
        BakeryStorageManager.simpanDaftarDisukai(this, DisukaiFragment.daftarResepDisukai)

        RecipeRepository.berandaResepCache.find {
            (resepId != null && resepId > 0L && it.id == resepId) || it.judul.equals(currentJudul, ignoreCase = true)
        }?.apply {
            if (resepId != null && resepId > 0L && id == null) id = resepId
            isFavorite = liked
            isDisukai = liked
            this.likeCount = count
        }
    }

    private fun updateLikeUI() {
        if (isLiked) {
            binding.ivLikeDetail.setImageResource(R.drawable.ic_heart_filled)
            binding.ivLikeDetail.imageTintList = ColorStateList.valueOf(Color.parseColor("#FF3B30"))
            binding.btnLikeDetail.setCardBackgroundColor(Color.parseColor("#FFE8E6"))
            binding.btnLikeDetail.strokeColor = Color.parseColor("#FF3B30")
            binding.tvLikeCountDetail.setTextColor(Color.parseColor("#C62828"))
        } else {
            binding.ivLikeDetail.setImageResource(R.drawable.ic_heart_outline)
            binding.ivLikeDetail.imageTintList = ColorStateList.valueOf(Color.parseColor("#802C3E"))
            binding.btnLikeDetail.setCardBackgroundColor(Color.parseColor("#FCEBE5"))
            binding.btnLikeDetail.strokeColor = Color.parseColor("#D7B5AE")
            binding.tvLikeCountDetail.setTextColor(Color.parseColor("#802C3E"))
        }
        binding.tvLikeCountDetail.text = "$likeCount Suka"
    }

    // =========================================================================
    // DATA PRESET KATALOG BAWAAN (HANYA UNTUK RESEP KATALOG RESMI)
    // =========================================================================
    private fun muatResepDubaiCookies() {
        tampilkanDaftarLangkah(
            listOf(
                "Lelehkan cokelat putih couverture dengan metode tim. Campurkan dengan kunafa panggang, pasta pistachio, dan pistachio cincang hingga merata.",
                "Bagi adonan isi menjadi 8 bagian sama besar, padatkan dan bentuk bulat, lalu simpan di kulkas selama 30 menit agar set.",
                "Lelehkan mentega dan marshmallow di teflon api kecil hingga halus. Masukkan susu bubuk skim dan bubuk kakao, aduk cepat sampai elastis.",
                "Ratakan adonan marshmallow di atas loyang beralas kertas roti. Ambil adonan isi dari kulkas, lalu bungkus rapat dengan lapisan chewy cokelat.",
                "Gulingkan di atas bubuk kakao hingga tertutup rata, dinginkan di kulkas 20–30 menit, dan sajikan pada suhu ruang agar tekstur kenyalnya maksimal."
            )
        )
        tampilkanBahanPengganti("• Kunafa panggang dapat diganti dengan pastry Kataifi sangrai atau mi kunafa halus.\n• Pasta pistachio dapat diganti dengan selai kacang atau pasta hazelnut.\n• Susu bubuk skim dapat diganti dengan susu bubuk full cream.")

        bindIngredientTabs(
            kiriUtama = "• Kunafa panggang\n• Pasta pistachio\n• Cokelat putih couverture\n• Pistachio cincang",
            kananUtama = "• Marshmallow\n• Mentega tawar\n• Susu bubuk skim\n• Bubuk kakao (isi & topping)",
            kiriSendok = "• 1 1/2 cangkir kunafa\n• 1/2 cangkir pasta pistachio\n• 2 sdm cokelat putih leleh\n• 2 sdm pistachio cincang",
            kananSendok = "• 2 cangkir marshmallow\n• 2 sdm mentega tawar\n• 1 sdm susu bubuk skim\n• 2 sdm bubuk kakao",
            kiriGram = "• 160 gr kunafa panggang\n• 135 gr pasta pistachio\n• 32 gr cokelat putih couverture\n• 20 gr pistachio cincang",
            kananGram = "• 130 gr marshmallow\n• 30 gr mentega tawar\n• 12 gr susu bubuk skim\n• 18 gr bubuk kakao + topping secukupnya"
        )
    }

    private fun muatResepCaramelApple() {
        tampilkanDaftarLangkah(
            listOf(
                "Kocok krim kental, bumbu pai apel, dan 3 sdm saus karamel dengan mikser kecepatan sedang hingga membentuk puncak kaku (sekitar 2 menit).",
                "Hancurkan 6 biskuit graham dalam mangkuk untuk taburan sekeliling. Oleskan 1/3 cangkir krim kocok di dasar piring panjang.",
                "Olesi setiap biskuit dengan 1 sdm krim kocok dan 1 sdt selai apel, lalu susun tegak secara vertikal di piring hingga membentuk gulungan kue.",
                "Tutup rapat seluruh permukaan atas dan samping gulungan dengan sisa krim kocok, lalu simpan di kulkas selama 6–8 jam.",
                "Siram kue dingin dengan sisa 1 sdm saus karamel, baluri sekeliling kue dengan remah biskuit graham, lalu iris secara diagonal."
            )
        )
        tampilkanBahanPengganti("• Biskuit graham rasa kayu manis dapat diganti biskuit gandum atau biskuit renyah rasa vanila.")

        bindIngredientTabs(
            kiriUtama = "• Krim kental\n• Bumbu pai apel\n• Saus karamel (Smucker's®)",
            kananUtama = "• Biskuit graham kayu manis\n• Selai apel",
            kiriSendok = "• 1 1/2 cangkir krim kental\n• 1/2 sdt bumbu pai apel\n• 1/4 cangkir saus karamel",
            kananSendok = "• 28 biskuit graham kayu manis\n• 1/2 cangkir selai apel",
            kiriGram = "• 360 ml krim kental\n• 2 gr bumbu pai apel\n• 60 ml saus karamel",
            kananGram = "• 280 gr biskuit graham kayu manis\n• 150 gr selai apel"
        )
    }

    private fun muatResepFudgyBrownies() {
        tampilkanDaftarLangkah(
            listOf(
                "Tim dark cooking chocolate potongan, margarin BlueBand, dan minyak goreng di atas panci air mendidih hingga meleleh lezat.",
                "Kocok telur dan gula pasir hingga merata, lalu diamkan adonan selama 10 menit agar gula benar-benar larut sempurna.",
                "Tuangkan campuran cokelat dan margarin leleh ke dalam adonan telur, lalu aduk hingga tercampur rata.",
                "Ayak tepung terigu dan cokelat bubuk agar tidak menggumpal, campurkan ke dalam adonan lalu aduk hingga merata.",
                "Tuang ke loyang beralas kertas roti, hentakkan beberapa kali, taburi chocochips, lalu panggang oven suhu 160°C (api atas bawah) selama 40 menit."
            )
        )
        tampilkanBahanPengganti("• Margarin BlueBand dapat diganti dengan mentega tawar untuk aroma gurih yang lebih tajam.\n• Minyak goreng dapat diganti dengan minyak canola atau minyak kelapa murni.")

        bindIngredientTabs(
            kiriUtama = "• Dark Cooking Chocolate\n• Gula Pasir\n• Margarin BlueBand\n• Minyak Goreng",
            kananUtama = "• Tepung Terigu\n• Cokelat Bubuk\n• Telur Ayam\n• Chocochips (Topping)",
            kiriSendok = "• 1 1/2 cangkir DCC potongan\n• 16 sdm Gula Pasir\n• 6 sdm Margarin BlueBand\n• 3 sdm Minyak Goreng",
            kananSendok = "• 12 sdm Tepung Terigu\n• 6 sdm Cokelat Bubuk\n• 3 butir Telur Ayam\n• Chocochips secukupnya",
            kiriGram = "• 225 gr Dark Cooking Chocolate\n• 240 gr Gula Pasir\n• 90 gr Margarin BlueBand\n• 45 ml Minyak Goreng",
            kananGram = "• 150 gr Tepung Terigu\n• 60 gr Cokelat Bubuk\n• 3 butir Telur Ayam\n• Chocochips secukupnya"
        )
    }

    private fun muatResepSourdough() {
        tampilkanDaftarLangkah(
            listOf(
                "Campurkan tepung terigu protein tinggi, air matang, dan starter sourdough aktif. Istirahatkan adonan (autolyse) selama 45 menit.",
                "Tambahkan garam halus, lalu lakukan teknik stretch and fold sebanyak 4 kali dengan jeda 30 menit.",
                "Bentuk adonan (shaping) menjadi bulat padat, masukkan ke wadah banneton yang diayaki tepung beras.",
                "Simpan adonan dalam kulkas (cold fermentation) selama 8–12 jam untuk memunculkan cita rasa gurih asam alami.",
                "Kerat permukaan adonan dengan silet dapur, lalu panggang dalam Dutch Oven tertutup suhu 230°C selama 45 menit hingga garing renyah."
            )
        )
        tampilkanBahanPengganti("• Starter sourdough buatan sendiri dapat diganti dengan ragi instan + sedikit yogurt tanpa rasa.")

        bindIngredientTabs(
            kiriUtama = "• Tepung Protein Tinggi\n• Starter Sourdough Aktif\n• Air Matang",
            kananUtama = "• Garam Laut (Sea Salt)\n• Tepung Beras (dusting)",
            kiriSendok = "• 4 cangkir Tepung Terigu\n• 1/2 cangkir Starter Sourdough\n• 1 1/2 cangkir Air Matang",
            kananSendok = "• 2 sdt Garam Laut\n• Tepung Beras Secukupnya",
            kiriGram = "• 500 gr Tepung Protein Tinggi\n• 100 gr Starter Sourdough\n• 350 ml Air Matang",
            kananGram = "• 10 gr Garam Laut\n• Tepung Beras Secukupnya"
        )
    }

    private fun muatResepLavaCake() {
        tampilkanDaftarLangkah(
            listOf(
                "Lelehkan cokelat hitam dan mentega dalam wadah tahan panas di atas air mendidih.",
                "Kocok telur dan gula pasir menggunakan whisk hingga mengembang dan berwarna pucat.",
                "Campurkan adonan cokelat leleh dan tepung terigu ke kocokan telur secara perlahan.",
                "Tuangkan adonan ke dalam cetakan ramekin yang sudah diolesi mentega dan bubuk cokelat.",
                "Panggang selama 10-12 menit hingga pinggirannya matang namun bagian tengah tetap leleh."
            )
        )
        tampilkanBahanPengganti("• Mentega dapat diganti dengan margarin kualitas tinggi atau minyak kelapa.")

        bindIngredientTabs(
            kiriUtama = "• Cokelat Hitam (DCC)\n• Mentega\n• Telur Ayam\n• Gula Pasir\n• Tepung Terigu",
            kananUtama = "• Ekstrak Vanila\n• Garam Halus\n• Gula Halus Tabur\n• Es Krim Vanila",
            kiriSendok = "• 1 cangkir Cokelat Hitam\n• 1/2 cangkir Mentega\n• 2 butir Telur\n• 4 sdm Gula Pasir",
            kananSendok = "• 3 sdm Tepung Terigu\n• 1 sdt Ekstrak Vanila\n• 1/4 sdt Garam",
            kiriGram = "• 170 gr Cokelat Hitam\n• 115 gr Mentega\n• 2 Butir Telur\n• 50 gr Gula Pasir",
            kananGram = "• 30 gr Tepung Terigu\n• 5 ml Ekstrak Vanila\n• 2 gr Garam"
        )
    }

    private fun muatResepRainbowCake() {
        tampilkanDaftarLangkah(
            listOf(
                "Kocok telur, gula pasir, dan SP menggunakan mikser dengan kecepatan tinggi hingga mengembang kental dan berjejak.",
                "Masukkan tepung terigu dan susu bubuk yang sudah diayak, aduk balik dengan spatula. Tuang margarin cair dan aduk rata.",
                "Bagi adonan menjadi 6 bagian sama rata, lalu beri masing-masing pewarna makanan (merah, jingga, kuning, hijau, biru, ungu).",
                "Kukus atau panggang setiap lapisan loyang secara terpisah selama 10–12 menit hingga matang. Biarkan dingin sepenuhnya.",
                "Susun lapisan kue berurutan, olesi buttercream di antara setiap lapisan, lalu lapisi seluruh permukaan kue hingga rapi."
            )
        )
        tampilkanBahanPengganti("• Buttercream dapat diganti dengan cream cheese frosting untuk cita rasa gurih legit.")

        bindIngredientTabs(
            kiriUtama = "• Telur Ayam\n• Gula Pasir\n• SP / Emulsifier\n• Tepung Terigu Protein Sedang",
            kananUtama = "• Susu Bubuk\n• Margarin Leleh\n• Pewarna Makanan Pelangi\n• Buttercream",
            kiriSendok = "• 4 butir Telur\n• 12 sdm Gula Pasir\n• 1 sdt SP\n• 15 sdm Tepung Terigu",
            kananSendok = "• 3 sdm Susu Bubuk\n• 10 sdm Margarin Leleh\n• Pewarna Secukupnya\n• Buttercream",
            kiriGram = "• 4 butir Telur\n• 150 gr Gula Pasir\n• 5 gr SP\n• 150 gr Tepung Terigu",
            kananGram = "• 20 gr Susu Bubuk\n• 100 gr Margarin Leleh\n• Pewarna Pelangi\n• 200 gr Buttercream"
        )
    }

    private fun muatResepCookies() {
        tampilkanDaftarLangkah(
            listOf(
                "Kocok mentega tawar, gula palem, dan gula pasir hingga lembut dan menyatu mengembang.",
                "Tambahkan telur dan ekstrak vanila, kocok sebentar hingga adonan tercampur rata.",
                "Ayak tepung terigu, baking soda, dan garam. Masukkan ke adonan basah lalu aduk lipat menggunakan spatula.",
                "Campurkan choco chips ke dalam adonan. Sendokkan adonan bulat-bulat di atas loyang beralas kertas roti.",
                "Panggang dalam oven suhu 170°C selama 10–12 menit hingga bagian tepinya agak keemasan namun tengahnya tetap lembut."
            )
        )
        tampilkanBahanPengganti("• Gula palem bisa diganti penuh dengan gula pasir, namun aroma karamel harumnya akan berkurang.")

        bindIngredientTabs(
            kiriUtama = "• Mentega Tawar\n• Gula Palem (Brown Sugar)\n• Gula Pasir\n• Telur Ayam",
            kananUtama = "• Tepung Terigu\n• Baking Soda\n• Choco Chips\n• Ekstrak Vanila & Garam",
            kiriSendok = "• 8 sdm Mentega Tawar\n• 6 sdm Gula Palem\n• 4 sdm Gula Pasir\n• 1 butir Telur",
            kananSendok = "• 14 sdm Tepung Terigu\n• 1/2 sdt Baking Soda\n• 1 cangkir Choco Chips",
            kiriGram = "• 115 gr Mentega Tawar\n• 100 gr Gula Palem\n• 50 gr Gula Pasir\n• 1 butir Telur",
            kananGram = "• 180 gr Tepung Terigu\n• 3 gr Baking Soda\n• 150 gr Choco Chips"
        )
    }

    private fun muatResepCheesecake() {
        tampilkanDaftarLangkah(
            listOf(
                "Campur remahan biskuit graham, mentega cair, dan gula pasir hingga merata.",
                "Tekan adonan biskuit ke dasar loyang secara merata lalu bekukan selama 10 menit.",
                "Kocok keju krim, labu, gula merah, dan bumbu pai labu sampai halus.",
                "Tuangkan adonan labu di atas lapisan biskuit dan ratakan permukaannya.",
                "Simpan dalam kulkas minimal 4 jam sebelum dipotong dan disajikan."
            )
        )
        tampilkanBahanPengganti("• Mentega cair dapat diganti dengan minyak kelapa cair.")

        bindIngredientTabs(
            kiriUtama = "• Remahan biskuit graham\n• Mentega cair\n• Gula pasir\n• Puree labu kuning\n• Keju krim\n• Gula merah",
            kananUtama = "• Bumbu pai labu\n• Cokelat putih\n• Krim kental\n• Gula halus\n• Ekstrak vanila",
            kiriSendok = "• 1 1/4 cangkir remahan biskuit graham\n• 1/3 cangkir mentega cair\n• 2 sendok makan gula pasir\n• 1 kaleng (15 ons) labu\n• 1 kemasan (8 ons) keju krim",
            kananSendok = "• 2 sendok teh bumbu pai labu\n• 8 ons cokelat putih\n• 3/4 cangkir krim kental\n• 1/4 cangkir gula halus",
            kiriGram = "• 150 gr biskuit graham\n• 75 gr mentega cair\n• 30 gr gula pasir\n• 425 gr puree labu\n• 225 gr keju krim",
            kananGram = "• 10 gr bumbu pai labu\n• 225 gr cokelat putih\n• 180 ml krim kental\n• 30 gr gula halus"
        )
    }

    private fun bindIngredientTabs(
        kiriUtama: String,
        kananUtama: String,
        kiriSendok: String,
        kananSendok: String,
        kiriGram: String,
        kananGram: String
    ) {
        binding.btnTabBahanUtama.setOnClickListener {
            setActiveTab(binding.btnTabBahanUtama, binding.btnTabTakaranSendok, binding.btnTabTakaranGram)
            binding.tvBahanKiri.text = kiriUtama
            binding.tvBahanKanan.text = kananUtama
        }

        binding.btnTabTakaranSendok.setOnClickListener {
            setActiveTab(binding.btnTabTakaranSendok, binding.btnTabBahanUtama, binding.btnTabTakaranGram)
            binding.tvBahanKiri.text = kiriSendok
            binding.tvBahanKanan.text = kananSendok
        }

        binding.btnTabTakaranGram.setOnClickListener {
            setActiveTab(binding.btnTabTakaranGram, binding.btnTabBahanUtama, binding.btnTabTakaranSendok)
            binding.tvBahanKiri.text = kiriGram
            binding.tvBahanKanan.text = kananGram
        }

        binding.btnTabBahanUtama.performClick()
    }

    private fun setupBottomNavigation() {
        val bottomNav = binding.bottomNavMain
        bottomNav.selectedItemId = R.id.nav_beranda

        bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_beranda -> {
                    bukaMainActivityDenganTarget("TARGET_BERANDA")
                    true
                }
                R.id.nav_unggah -> {
                    bukaMainActivityDenganTarget("TARGET_UNGGAH")
                    true
                }
                R.id.nav_jelajah -> {
                    bukaMainActivityDenganTarget("TARGET_JELAJAH")
                    true
                }
                R.id.nav_profil -> {
                    bukaMainActivityDenganTarget("TARGET_PROFIL")
                    true
                }
                else -> false
            }
        }
    }

    private fun bukaMainActivityDenganTarget(target: String) {
        val intent = Intent(this, MainActivity::class.java).apply {
            putExtra("EXTRA_NAV_TARGET", target)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        startActivity(intent)
        overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (binding.layoutCakeAnimationOverlay.visibility == View.VISIBLE) {
            binding.layoutCakeAnimationOverlay.visibility = View.GONE
            return
        }
        super.onBackPressed()
        overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
    }

    private fun jalankanPunchZoomFoto() {
        val thumb = binding.ivDetailThumb
        thumb.pivotX = thumb.width / 2f
        thumb.pivotY = thumb.height / 2f

        thumb.animate()
            .scaleX(1.30f)
            .scaleY(1.30f)
            .setDuration(260)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .withEndAction {
                thumb.animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .setDuration(520)
                    .setInterpolator(android.view.animation.OvershootInterpolator(2.2f))
                    .start()
            }
            .start()
    }

    private fun setActiveTab(selected: MaterialButton, unselected1: MaterialButton, unselected2: MaterialButton) {
        val density = resources.displayMetrics.density
        val bounceElevation = 6f * density
        val bounceTranslationY = -10f * density

        selected.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#802C3E"))
        selected.setTextColor(Color.parseColor("#FFF9F8"))
        selected.strokeWidth = 0
        selected.elevation = bounceElevation

        selected.animate()
            .scaleX(1.08f)
            .scaleY(1.08f)
            .translationY(bounceTranslationY)
            .setDuration(260)
            .setInterpolator(android.view.animation.OvershootInterpolator(2.5f))
            .start()

        val unselectedBg = ColorStateList.valueOf(Color.parseColor("#FCEBE5"))
        val unselectedTextColor = Color.parseColor("#802C3E")

        for (unselected in listOf(unselected1, unselected2)) {
            unselected.backgroundTintList = unselectedBg
            unselected.setTextColor(unselectedTextColor)
            unselected.strokeColor = ColorStateList.valueOf(Color.parseColor("#D7B5AE"))
            unselected.strokeWidth = 1
            unselected.elevation = 0f

            unselected.animate()
                .scaleX(1.0f)
                .scaleY(1.0f)
                .translationY(0f)
                .setDuration(200)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
        }

        binding.tvBahanKiri.alpha = 0f
        binding.tvBahanKanan.alpha = 0f
        binding.tvBahanKiri.animate().alpha(1f).setDuration(220).start()
        binding.tvBahanKanan.animate().alpha(1f).setDuration(220).start()
    }

    private fun animasiKueBerputarNongol(gambarResId: Int, judulKue: String) {
        val overlay = binding.layoutCakeAnimationOverlay
        val cardCake = binding.cardSpinningCake
        val ivCake = binding.ivSpinningCake
        val tvText = binding.tvSpinningCakeText

        ivCake.setImageResource(gambarResId)
        tvText.text = "✨ $judulKue ✨"
        overlay.visibility = View.VISIBLE

        val popSpin = android.view.animation.AnimationUtils.loadAnimation(this, R.anim.cake_pop_spin)
        cardCake.startAnimation(popSpin)

        fun tutupOverlay() {
            if (overlay.visibility == View.VISIBLE) {
                val fadeOut = android.view.animation.AnimationUtils.loadAnimation(this, R.anim.fade_out)
                fadeOut.setAnimationListener(object : android.view.animation.Animation.AnimationListener {
                    override fun onAnimationStart(animation: android.view.animation.Animation?) {}
                    override fun onAnimationEnd(animation: android.view.animation.Animation?) {
                        overlay.visibility = View.GONE
                    }
                    override fun onAnimationRepeat(animation: android.view.animation.Animation?) {}
                })
                overlay.startAnimation(fadeOut)
            }
        }

        overlay.setOnClickListener { tutupOverlay() }
        overlay.postDelayed({
            if (!isFinishing && !isDestroyed) {
                tutupOverlay()
            }
        }, 1800)
    }

    // =========================================================================
    // RENDER BAHAN RESEP DARI SUPABASE (TABEL: bahan_resep / KOLOM RESEP)
    // =========================================================================
    private fun tampilkanBahanSupabase(listBahan: List<BahanResep>) {
        val bahanUtama = listBahan.filter {
            (it.tipe_bahan == null || !it.tipe_bahan.equals("pengganti", ignoreCase = true)) &&
                it.nama_bahan.isNotBlank()
        }
        val bahanPengganti = listBahan.filter {
            it.tipe_bahan != null && it.tipe_bahan.equals("pengganti", ignoreCase = true) &&
                it.nama_bahan.isNotBlank()
        }

        if (bahanPengganti.isNotEmpty()) {
            tampilkanBahanPengganti(bahanPengganti.joinToString("\n") { "• ${it.nama_bahan.trim()}" })
        } else {
            tampilkanBahanPengganti("")
        }

        if (bahanUtama.isEmpty()) {
            setupEmptyIngredientsView()
            return
        }

        val half = (bahanUtama.size + 1) / 2
        val kiriList = bahanUtama.take(half)
        val kananList = bahanUtama.drop(half)

        val kiriUtama = kiriList.joinToString("\n") { "• ${it.nama_bahan.trim()}" }
        val kananUtama = kananList.joinToString("\n") { "• ${it.nama_bahan.trim()}" }

        val kiriSendok = kiriList.joinToString("\n") {
            val sdm = it.takaran_sendok?.trim().orEmpty()
            "• ${if (sdm.isNotEmpty()) "$sdm " else ""}${it.nama_bahan.trim()}"
        }
        val kananSendok = kananList.joinToString("\n") {
            val sdm = it.takaran_sendok?.trim().orEmpty()
            "• ${if (sdm.isNotEmpty()) "$sdm " else ""}${it.nama_bahan.trim()}"
        }

        val kiriGram = kiriList.joinToString("\n") {
            val gr = it.takaran_gram?.trim().orEmpty()
            "• ${if (gr.isNotEmpty()) "$gr " else ""}${it.nama_bahan.trim()}"
        }
        val kananGram = kananList.joinToString("\n") {
            val gr = it.takaran_gram?.trim().orEmpty()
            "• ${if (gr.isNotEmpty()) "$gr " else ""}${it.nama_bahan.trim()}"
        }

        bindIngredientTabs(
            kiriUtama = kiriUtama,
            kananUtama = kananUtama,
            kiriSendok = kiriSendok,
            kananSendok = kananSendok,
            kiriGram = kiriGram,
            kananGram = kananGram
        )
    }
}
