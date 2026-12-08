@file:OptIn(
    io.github.jan.supabase.annotations.SupabaseExperimental::class,
    kotlinx.serialization.InternalSerializationApi::class
)
package com.example.bakerys

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class BerandaFragment : Fragment() {

    private lateinit var rvTren: RecyclerView
    private lateinit var adapterResep: ResepAdapter
    private lateinit var etSearch: EditText
    private lateinit var cardBakeOfTheDay: MaterialCardView
    private var ivBakeOfTheDay: ImageView? = null
    private var tvBakeOfTheDayWaktu: TextView? = null
    private var tvBakeOfTheDayJudul: TextView? = null
    private var tvBakeOfTheDayDeskripsi: TextView? = null
    private var floatingAnimator: ObjectAnimator? = null
    private var shimmerAnimator: ObjectAnimator? = null
    private var bellAnimator: ObjectAnimator? = null
    private var activeCategory: String = "Semua"

    // Daftar lengkap semua resep makanan & kue
    private val semuaDataResep = listOf(
        ResepModel(judul = "San Francisco Sourdough", deskripsi = "Hard • 12h", gambar = R.drawable.sourdough1),
        ResepModel(judul = "Country Loaf Sourdough", deskripsi = "Medium • 8h", gambar = R.drawable.sourdough2),
        ResepModel(judul = "Borodinsky Bread", deskripsi = "Medium • 10h", gambar = R.drawable.borondisky),
        ResepModel(judul = "Baguette Sourdough", deskripsi = "Medium • 6h", gambar = R.drawable.baguete),
        ResepModel(judul = "Plain Sourdough", deskripsi = "Easy • 5h", gambar = R.drawable.plainsourdough),
        ResepModel(judul = "Walnut & Raisin Bread", deskripsi = "Easy • 1h 20m", gambar = R.drawable.walnut),

        ResepModel(judul = "Chocolate Lava Cakes", deskripsi = "Easy • 45m", gambar = R.drawable.lava_cakes),
        ResepModel(judul = "Caramel Apple Magic Fridge Cake", deskripsi = "Medium • 1h 10m", gambar = R.drawable.caramel),
        ResepModel(judul = "Rainbow Cake", deskripsi = "Easy • 55m", gambar = R.drawable.rainbow),
        ResepModel(judul = "Fudgy Brownies", deskripsi = "Easy • 1h 20m", gambar = R.drawable.classic_choco_brownies),
        ResepModel(judul = "Cheesecake Bars", deskripsi = "Medium • 3h 30m", gambar = R.drawable.no_bake_pumpkin_cheesecake_bars),

        ResepModel(judul = "Classic Cookies", deskripsi = "Easy • 35m", gambar = R.drawable.cookies),
        ResepModel(judul = "Kue Kering Nastar Klasik", deskripsi = "Easy • 50m", gambar = R.drawable.nastar),
        ResepModel(judul = "Butter Cookies", deskripsi = "Easy • 60m", gambar = R.drawable.butter),
        ResepModel(judul = "Kastengel Keju Spesial", deskripsi = "Easy • 45m", gambar = R.drawable.kastangel_keju),
        ResepModel(judul = "Classic Lidah Kucing", deskripsi = "Easy • 40m", gambar = R.drawable.kucing),
        ResepModel(judul = "Kue Kuping Gajah Renyah", deskripsi = "Easy • 45m", gambar = R.drawable.gajah)
    )

    // Daftar dinamis yang menggabungkan resep Supabase dan lokal
    private val daftarSemuaResep = mutableListOf<ResepModel>()

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_beranda, container, false)

        // 1. Tombol Notifikasi
        val btnNotifikasi = view.findViewById<ImageView>(R.id.btnNotifikasi)
        btnNotifikasi?.setOnClickListener {
            val bottomSheet = NotifikasiBottomSheet()
            bottomSheet.show(parentFragmentManager, "NotifikasiBottomSheet")
        }

        // 2. Inisialisasi Kartu Utama Bake of the Day (Dinamis sesuai resep terbaru / rotasi harian)
        cardBakeOfTheDay = view.findViewById(R.id.cardBakeOfTheDay)
        ivBakeOfTheDay = view.findViewById(R.id.ivBakeOfTheDay)
        tvBakeOfTheDayWaktu = view.findViewById(R.id.tvBakeOfTheDayWaktu)
        tvBakeOfTheDayJudul = view.findViewById(R.id.tvBakeOfTheDayJudul)
        tvBakeOfTheDayDeskripsi = view.findViewById(R.id.tvBakeOfTheDayDeskripsi)

        // 3. Set Up RecyclerView Resep
        rvTren = view.findViewById(R.id.rvKueTren)
        rvTren.layoutManager = GridLayoutManager(requireContext(), 2)
        val initialSource = if (RecipeRepository.berandaResepCache.isNotEmpty()) {
            RecipeRepository.berandaResepCache + semuaDataResep
        } else {
            semuaDataResep
        }
        daftarSemuaResep.clear()
        daftarSemuaResep.addAll(bersihkanDaftarResepBeranda(requireContext(), initialSource))

        perbaruiBakeOfTheDay(daftarSemuaResep.toList())
        adapterResep = ResepAdapter(daftarSemuaResep.toList())
        rvTren.adapter = adapterResep

        // 4. Jalankan Animasi Halaman Beranda
        jalankanAnimasiBeranda(view)

        // 5. Set Up Kolom Pencarian & Keyboard Otomatis Muncul Saat Diklik
        etSearch = view.findViewById(R.id.etSearch)
        val layoutSearchBar = view.findViewById<View>(R.id.layoutSearchBar)
        val ivSearchIcon = view.findViewById<View>(R.id.ivSearchIcon)

        fun tampilkanKeyboard() {
            etSearch.requestFocus()
            val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(etSearch, InputMethodManager.SHOW_IMPLICIT)
        }

        // Deteksi sentuhan langsung pada kolom input
        etSearch.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                tampilkanKeyboard()
                v.performClick()
            }
            false
        }

        // Buka keyboard saat kolom teks diklik
        etSearch.setOnClickListener {
            tampilkanKeyboard()
        }

        // Buka keyboard saat kolom teks mendapatkan fokus
        etSearch.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                tampilkanKeyboard()
            }
        }

        // Buka keyboard saat kotak pencarian atau ikon loop diklik
        layoutSearchBar?.setOnClickListener {
            tampilkanKeyboard()
        }
        ivSearchIcon?.setOnClickListener {
            tampilkanKeyboard()
        }

        // Sembunyikan keyboard saat menekan tombol Search / Enter pada keyboard
        etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(etSearch.windowToken, 0)
                etSearch.clearFocus()
                true
            } else {
                false
            }
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                filterResep(s.toString())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // 6. Popup Menu Pengurutan Resep (Ikon Filter)
        val btnFilterIcon = view.findViewById<ImageView>(R.id.btnFilterIcon)
        btnFilterIcon?.setOnClickListener { viewAnchor ->
            val popup = PopupMenu(requireContext(), viewAnchor)
            popup.menu.add(0, 1, 0, "Urutkan: Terbaru ke Terlama")
            popup.menu.add(0, 2, 1, "Urutkan: Terlama ke Terbaru")
            popup.menu.add(0, 3, 2, "Reset ke Default")

            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> {
                        updateDataResep(daftarSemuaResep.reversed())
                        true
                    }
                    2, 3 -> {
                        updateDataResep(daftarSemuaResep)
                        true
                    }
                    else -> false
                }
            }
            popup.show()
        }

        // 7. Inisialisasi & Listener Tombol Filter Kategori
        val btnSemua = view.findViewById<MaterialButton>(R.id.btnKategoriSemua)
        val btnSourdough = view.findViewById<MaterialButton>(R.id.btnKategoriSourdough)
        val btnKue = view.findViewById<MaterialButton>(R.id.btnKategoriKue)
        val btnKueKering = view.findViewById<MaterialButton>(R.id.btnKategoriKueKering)

        val daftarTombol = listOfNotNull(btnSemua, btnSourdough, btnKue, btnKueKering)

        // Set tombol 'Semua' aktif secara awal dengan animasi naik
        btnSemua?.let { aturWarnaTombolAktif(it, daftarTombol) }

        btnSemua?.setOnClickListener {
            activeCategory = "Semua"
            aturWarnaTombolAktif(btnSemua, daftarTombol)
            etSearch.setText("")
            cardBakeOfTheDay.visibility = View.VISIBLE
            updateDataResep(daftarSemuaResep)
        }

        btnSourdough?.setOnClickListener {
            activeCategory = "Sourdough"
            aturWarnaTombolAktif(btnSourdough, daftarTombol)
            etSearch.setText("")
            cardBakeOfTheDay.visibility = View.GONE
            updateDataResep(filterByCategory(daftarSemuaResep, activeCategory))
        }

        btnKue?.setOnClickListener {
            activeCategory = "Kue"
            aturWarnaTombolAktif(btnKue, daftarTombol)
            etSearch.setText("")
            cardBakeOfTheDay.visibility = View.GONE
            updateDataResep(filterByCategory(daftarSemuaResep, activeCategory))
        }

        btnKueKering?.setOnClickListener {
            activeCategory = "KueKering"
            aturWarnaTombolAktif(btnKueKering, daftarTombol)
            etSearch.setText("")
            cardBakeOfTheDay.visibility = View.GONE
            updateDataResep(filterByCategory(daftarSemuaResep, activeCategory))
        }

        // Sinkronisasi kategori dari Supabase
        viewLifecycleOwner.lifecycleScope.launch {
            val listKategori = BakeryStorageManager.ambilDaftarKategori()
            if (listKategori.isNotEmpty()) {
                Log.d("SUPABASE_KATEGORI", "Berhasil sinkronisasi ${listKategori.size} kategori dari Supabase: ${listKategori.map { it.nama_kategori.trim() }}")
            }
        }

        return view
    }

    private fun jalankanAnimasiBeranda(rootView: View) {
        // 1. Kartu Bake of the Day mengambang naik-turun terus-menerus
        floatingAnimator = ObjectAnimator.ofFloat(cardBakeOfTheDay, "translationY", -8f, 8f).apply {
            duration = 2000
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }

        // 2. Kilau cahaya menyapu kartu Bake of the Day terus-menerus
        val viewShimmer = rootView.findViewById<View>(R.id.viewShimmerCard)
        viewShimmer?.let { shimmer ->
            shimmerAnimator = ObjectAnimator.ofFloat(shimmer, "translationX", -220f, 1100f).apply {
                duration = 1700
                startDelay = 800
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
                interpolator = AccelerateDecelerateInterpolator()
                start()
            }
        }

        // 3. Ikon Lonceng Notifikasi berayun kiri-kanan terus-menerus
        val btnNotifikasi = rootView.findViewById<ImageView>(R.id.btnNotifikasi)
        btnNotifikasi?.let { bell ->
            bellAnimator = ObjectAnimator.ofFloat(bell, "rotation", -12f, 12f).apply {
                duration = 900
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = AccelerateDecelerateInterpolator()
                start()
            }
        }

        // 4. Daftar resep meluncur naik dari bawah saat halaman dibuka
        rvTren.alpha = 0f
        rvTren.translationY = 60f
        rvTren.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(600)
            .setStartDelay(150)
            .start()
    }

    private fun filterByCategory(source: List<ResepModel>, category: String): List<ResepModel> {
        return when (category) {
            "Sourdough" -> source.filter {
                it.judul.contains("Sourdough", ignoreCase = true) ||
                    it.judul.contains("Bread", ignoreCase = true) ||
                    it.judul.contains("loaf", ignoreCase = true)
            }
            "Kue" -> source.filter {
                it.judul.contains("Cake", ignoreCase = true) ||
                    it.judul.contains("Brownies", ignoreCase = true) ||
                    it.judul.contains("Cheesecake", ignoreCase = true) ||
                    it.judul.contains("Ciskek", ignoreCase = true) ||
                    it.judul.contains("Kue", ignoreCase = true)
            }
            "KueKering" -> source.filter {
                it.judul.contains("Cookie", ignoreCase = true) ||
                    it.judul.contains("Cookies", ignoreCase = true) ||
                    it.judul.contains("Nastar", ignoreCase = true) ||
                    it.judul.contains("Kering", ignoreCase = true) ||
                    it.judul.contains("Butter", ignoreCase = true) ||
                    it.judul.contains("Kastengel", ignoreCase = true) ||
                    it.judul.contains("Lidah", ignoreCase = true) ||
                    it.judul.contains("Kuping", ignoreCase = true)
            }
            else -> source
        }
    }

    private fun applyActiveFilterAndRender() {
        val query = if (::etSearch.isInitialized) etSearch.text.toString() else ""
        if (query.isNotEmpty()) {
            filterResep(query)
        } else {
            cardBakeOfTheDay.visibility = if (activeCategory == "Semua") View.VISIBLE else View.GONE
            updateDataResep(filterByCategory(daftarSemuaResep, activeCategory))
        }
    }

    private fun filterResep(query: String) {
        if (query.isNotEmpty() || activeCategory != "Semua") {
            cardBakeOfTheDay.visibility = View.GONE
        } else {
            cardBakeOfTheDay.visibility = View.VISIBLE
        }

        val baseList = filterByCategory(daftarSemuaResep, activeCategory)
        val hasil = if (query.isEmpty()) {
            baseList
        } else {
            baseList.filter {
                it.judul.contains(query, ignoreCase = true) || it.deskripsi.contains(query, ignoreCase = true)
            }
        }
        updateDataResep(hasil)
    }

    private fun aturWarnaTombolAktif(btnAktif: MaterialButton, semuaTombol: List<MaterialButton>) {
        val density = resources.displayMetrics.density
        val bounceElevation = 6f * density
        val bounceTranslationY = -8f * density

        for (btn in semuaTombol) {
            btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FCEBE5"))
            btn.setTextColor(Color.parseColor("#802C3E"))
            btn.strokeColor = ColorStateList.valueOf(Color.parseColor("#D7B5AE"))
            btn.strokeWidth = 1
            btn.elevation = 0f

            // Tombol tidak terpilih kembali normal ke posisi semula
            btn.animate()
                .scaleX(1.0f)
                .scaleY(1.0f)
                .translationY(0f)
                .setDuration(200)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
        }

        btnAktif.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#802C3E"))
        btnAktif.setTextColor(Color.parseColor("#FFF9F8"))
        btnAktif.strokeWidth = 0
        btnAktif.elevation = bounceElevation

        // Animasi terangkat naik dan membal seperti navbar melengkung
        btnAktif.animate()
            .scaleX(1.08f)
            .scaleY(1.08f)
            .translationY(bounceTranslationY)
            .setDuration(260)
            .setInterpolator(android.view.animation.OvershootInterpolator(2.5f))
            .start()
    }

    private fun normalisasiJudul(judul: String): String {
        return judul.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
    }

    private fun isBakeOfTheDayOnlyTitle(judul: String): Boolean {
        return normalisasiJudul(judul) == "dubai chewy cookies"
    }

    private fun memilikiSumberUriValid(ctx: Context?, item: ResepModel): Boolean {
        val uriStr = item.fotoUrl?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
            ?: item.imageUri?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
            ?: return false

        return when {
            uriStr.startsWith("http://", ignoreCase = true) ||
                uriStr.startsWith("https://", ignoreCase = true) -> true
            uriStr.startsWith("data:image", ignoreCase = true) -> {
                val commaIdx = uriStr.indexOf(',')
                commaIdx != -1 && (uriStr.length - commaIdx) > 16
            }
            uriStr.startsWith("file://", ignoreCase = true) || uriStr.startsWith("/") -> {
                val path = if (uriStr.startsWith("file://", ignoreCase = true)) {
                    try { Uri.parse(uriStr).path } catch (_: Exception) { null }
                } else {
                    uriStr
                }
                !path.isNullOrEmpty() && File(path).let { it.exists() && it.length() > 0L }
            }
            uriStr.startsWith("content://", ignoreCase = true) -> {
                if (ctx == null) {
                    false
                } else {
                    try {
                        ctx.contentResolver.openInputStream(Uri.parse(uriStr))?.use { true } ?: false
                    } catch (_: Exception) {
                        false
                    }
                }
            }
            else -> false
        }
    }

    private fun bersihkanDaftarResepBeranda(ctx: Context?, rawList: List<ResepModel>): List<ResepModel> {
        val catalogMap = semuaDataResep.associateBy { normalisasiJudul(it.judul) }
        val seenIds = HashSet<Long>()
        val seenTitles = HashSet<String>()
        val cleaned = mutableListOf<ResepModel>()

        for (raw in rawList) {
            val normTitle = normalisasiJudul(raw.judul)
            if (normTitle.isEmpty()) continue
            // Bake of the Day tidak boleh disisipkan ke daftar grid Beranda
            if (isBakeOfTheDayOnlyTitle(raw.judul)) continue
            if (raw.id != null && raw.id!! > 0L && seenIds.contains(raw.id!!)) continue
            if (seenTitles.contains(normTitle)) continue

            val catalogMatch = catalogMap[normTitle]
            val hasValidUri = memilikiSumberUriValid(ctx, raw)

            val sanitizedItem = if (catalogMatch != null) {
                if (hasValidUri) {
                    raw.copy(
                        judul = catalogMatch.judul,
                        gambar = catalogMatch.gambar
                    )
                } else {
                    raw.copy(
                        judul = catalogMatch.judul,
                        gambar = catalogMatch.gambar,
                        fotoUrl = null,
                        imageUri = null
                    )
                }
            } else {
                val hasValidCustomDrawable = raw.gambar != null && raw.gambar != 0 && raw.gambar != R.drawable.dubai
                if (!hasValidUri && !hasValidCustomDrawable) {
                    // Singkirkan kartu tanpa foto valid atau yang hanya memakai fallback salah/tertukar
                    continue
                }
                if (hasValidUri) {
                    raw.copy(gambar = null)
                } else {
                    raw
                }
            }

            if (sanitizedItem.id != null && sanitizedItem.id!! > 0L) {
                seenIds.add(sanitizedItem.id!!)
            }
            seenTitles.add(normTitle)
            cleaned.add(sanitizedItem)
        }
        return cleaned
    }

    private fun updateDataResep(newData: List<ResepModel>) {
        val safeList = bersihkanDaftarResepBeranda(context, newData)
        adapterResep = ResepAdapter(safeList)
        rvTren.adapter = adapterResep

        // Animasi transisi halus setiap kali daftar resep diperbarui (klik kategori/filter)
        rvTren.alpha = 0f
        rvTren.translationY = 25f
        rvTren.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(350)
            .start()
    }

    private var syncJob: Job? = null

    private fun muatResepDanDisukaiParalel() {
        syncJob?.cancel()
        syncJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val ctx = context ?: return@launch
                coroutineScope {
                    val resepDeferred = async { BakeryStorageManager.ambilResepBerandaDariSupabase() }
                    val disukaiDeferred = async { BakeryStorageManager.muatResepDisukaiDariSupabase(ctx) }

                    val resepDb = resepDeferred.await()
                    val listDbDisukai = disukaiDeferred.await()

                    DisukaiFragment.daftarResepDisukai.clear()
                    DisukaiFragment.daftarResepDisukai.addAll(listDbDisukai)
                    BakeryStorageManager.simpanDaftarDisukai(ctx, DisukaiFragment.daftarResepDisukai)

                    if (resepDb.isNotEmpty()) {
                        val dbIds = resepDb.mapNotNull { it.id }
                        val sukaMap = BakeryStorageManager.ambilRingkasanSukaResep(ctx, dbIds)
                        val hasilGabung = mutableListOf<ResepModel>()
                        val catalogTitles = semuaDataResep.mapTo(HashSet()) { normalisasiJudul(it.judul) }

                        // 1. Resep buatan pengguna yang baru dipublikasikan: tampil paling atas di bawah Bake of the Day
                        val resepUserPublikasi = resepDb.filter { dbItem ->
                            val norm = normalisasiJudul(dbItem.judul)
                            norm.isNotEmpty() &&
                                !isBakeOfTheDayOnlyTitle(dbItem.judul) &&
                                !catalogTitles.contains(norm)
                        }
                        for (dbItem in resepUserPublikasi) {
                            if (!memilikiSumberUriValid(ctx, dbItem)) continue
                            val likeInfo = dbItem.id?.let { sukaMap[it] }
                            val baseItem = dbItem.copy(gambar = null)
                            val itemFinal = if (likeInfo != null) {
                                baseItem.copy(
                                    likeCount = likeInfo.first,
                                    isFavorite = likeInfo.second,
                                    isDisukai = likeInfo.second
                                )
                            } else baseItem
                            hasilGabung.add(itemFinal)
                        }

                        // 2. Resep katalog bawaan (dimulai dari San Francisco Sourdough)
                        for (item in semuaDataResep) {
                            val normItemTitle = normalisasiJudul(item.judul)
                            val dbMatch = resepDb.find { normalisasiJudul(it.judul) == normItemTitle }
                            val itemFinal = if (dbMatch != null) {
                                val likeInfo = dbMatch.id?.let { sukaMap[it] }
                                val hasValidUri = memilikiSumberUriValid(ctx, dbMatch)
                                val baseMatch = if (hasValidUri) {
                                    dbMatch.copy(judul = item.judul, gambar = item.gambar)
                                } else {
                                    dbMatch.copy(
                                        judul = item.judul,
                                        gambar = item.gambar,
                                        fotoUrl = null,
                                        imageUri = null
                                    )
                                }
                                if (likeInfo != null) {
                                    baseMatch.copy(
                                        likeCount = likeInfo.first,
                                        isFavorite = likeInfo.second,
                                        isDisukai = likeInfo.second
                                    )
                                } else baseMatch
                            } else {
                                item
                            }
                            hasilGabung.add(itemFinal)
                        }

                        val hasilBersih = bersihkanDaftarResepBeranda(ctx, hasilGabung)

                        RecipeRepository.berandaResepCache.clear()
                        RecipeRepository.berandaResepCache.addAll(hasilBersih)

                        daftarSemuaResep.clear()
                        daftarSemuaResep.addAll(hasilBersih)
                        // Bake of the Day membaca salinan read-only agar tidak memengaruhi/menyisipkan item ke grid
                        perbaruiBakeOfTheDay(hasilBersih)
                        if (::adapterResep.isInitialized) {
                            applyActiveFilterAndRender()
                        }
                    } else if (::adapterResep.isInitialized) {
                        val cleanedExisting = bersihkanDaftarResepBeranda(ctx, daftarSemuaResep.toList())
                        daftarSemuaResep.clear()
                        daftarSemuaResep.addAll(cleanedExisting)
                        perbaruiBakeOfTheDay(cleanedExisting)
                        applyActiveFilterAndRender()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("BERANDA_SUPABASE", "Gagal sinkronisasi resep Supabase: ${e.message}")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        muatResepDanDisukaiParalel()
    }

    private fun pilihBakeOfTheDay(source: List<ResepModel>): ResepModel {
        val ctx = context
        val catalogTitles = semuaDataResep.mapTo(HashSet()) { normalisasiJudul(it.judul) }
        val resepTerbaruUser = source.filter { item ->
            val norm = normalisasiJudul(item.judul)
            norm.isNotEmpty() &&
                !isBakeOfTheDayOnlyTitle(item.judul) &&
                !catalogTitles.contains(norm) &&
                (memilikiSumberUriValid(ctx, item) || (item.gambar != null && item.gambar != 0 && item.gambar != R.drawable.dubai))
        }
        val todayStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val newestUserItem = resepTerbaruUser.firstOrNull()
        // Jika ada resep baru yang diunggah hari ini (atau baru saja dipublikasikan di sesi ini), tampilkan langsung
        if (newestUserItem != null &&
            (newestUserItem.createdAt == null || newestUserItem.createdAt.startsWith(todayStr))
        ) {
            return newestUserItem
        }

        val pool = when {
            resepTerbaruUser.size >= 2 -> resepTerbaruUser
            resepTerbaruUser.size == 1 -> resepTerbaruUser + semuaDataResep.take(5)
            source.isNotEmpty() -> source
            else -> semuaDataResep
        }
        val dayIndex = ((System.currentTimeMillis() / 86_400_000L) % pool.size).toInt()
            .coerceIn(0, pool.lastIndex)
        return pool[dayIndex]
    }

    private fun perbaruiBakeOfTheDay(source: List<ResepModel>) {
        if (!::cardBakeOfTheDay.isInitialized) return
        val featured = pilihBakeOfTheDay(source)
        val fallbackRes = dapatkanGambarResepSesuai(featured.judul, featured.gambar)

        ImageLoaderHelper.loadImage(
            imageView = ivBakeOfTheDay,
            source = featured.fotoUrl,
            fallbackResId = fallbackRes,
            localUri = featured.imageUri
        )

        val waktuLabel = when {
            featured.waktuPanggang != null && featured.waktuPanggang > 0 -> {
                val porsiStr = if (!featured.porsi.isNullOrBlank()) "  •  ${featured.porsi}" else ""
                "⏱️ ${featured.waktuPanggang} Menit$porsiStr"
            }
            !featured.porsi.isNullOrBlank() -> "🍽️ ${featured.porsi}"
            featured.deskripsi.isNotBlank() -> featured.deskripsi
            else -> "✨ Pilihan Hari Ini"
        }

        tvBakeOfTheDayWaktu?.text = waktuLabel
        tvBakeOfTheDayJudul?.text = featured.judul
        tvBakeOfTheDayDeskripsi?.text = featured.tentang.ifBlank {
            featured.deskripsi.ifBlank { "Resep pilihan hari ini dari dapur Bakerys." }
        }

        cardBakeOfTheDay.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val durasiExtra = when {
                featured.waktuPanggang != null && featured.waktuPanggang > 0 -> {
                    val porsiStr = if (!featured.porsi.isNullOrBlank()) " • ${featured.porsi}" else ""
                    "⏱️ ${featured.waktuPanggang} Menit$porsiStr"
                }
                !featured.porsi.isNullOrBlank() -> featured.porsi
                featured.id == null && featured.deskripsi.isNotBlank() -> "⏱️ ${featured.deskripsi}"
                else -> ""
            }
            val intent = Intent(ctx, DetailResepActivity::class.java).apply {
                putExtra("EXTRA_JUDUL", featured.judul)
                putExtra("EXTRA_GAMBAR", fallbackRes)
                putExtra("EXTRA_FOTO_URL", featured.fotoUrl ?: featured.imageUri?.toString())
                if (featured.id != null) {
                    putExtra("EXTRA_RESEP_ID", featured.id)
                }
                putExtra("EXTRA_WAKTU", durasiExtra)
                putExtra("EXTRA_TENTANG", featured.tentang)
            }
            startActivity(intent)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        floatingAnimator?.cancel()
        shimmerAnimator?.cancel()
        bellAnimator?.cancel()
    }
}