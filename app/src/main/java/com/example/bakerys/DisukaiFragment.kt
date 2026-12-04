package com.example.bakerys

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch

@kotlinx.serialization.InternalSerializationApi
class DisukaiFragment : Fragment() {

    private lateinit var adapterDisukai: DisukaiAdapter
    private lateinit var rvDisukai: RecyclerView

    companion object {
        val daftarResepDisukai = mutableListOf<ResepModel>()

        fun tambahKeDisukai(resep: ResepModel) {
            val idx = daftarResepDisukai.indexOfFirst {
                it.judul.equals(resep.judul, ignoreCase = true) || (resep.id != null && it.id == resep.id)
            }
            if (idx >= 0) {
                daftarResepDisukai[idx] = resep.copy(isFavorite = true, isDisukai = true)
            } else {
                daftarResepDisukai.add(0, resep.copy(isFavorite = true, isDisukai = true))
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_disukai, container, false)

        rvDisukai = view.findViewById(R.id.rvDisukai)
        rvDisukai.layoutManager = LinearLayoutManager(requireContext())

        adapterDisukai = DisukaiAdapter(
            listDisukai = daftarResepDisukai,
            onItemClick = { resep ->
                val intent = Intent(requireContext(), DetailResepActivity::class.java).apply {
                    putExtra("EXTRA_JUDUL", resep.judul)
                    putExtra("EXTRA_GAMBAR", resep.gambar ?: R.drawable.dubai)
                    putExtra("EXTRA_FOTO_URL", resep.fotoUrl ?: resep.imageUri?.toString())
                    if (resep.id != null) {
                        putExtra("EXTRA_RESEP_ID", resep.id)
                    }

                    val durasiFormat = when {
                        resep.waktuPanggang != null && resep.waktuPanggang > 0 -> {
                            val porsiStr = if (!resep.porsi.isNullOrBlank()) " • ${resep.porsi}" else ""
                            "⏱️ ${resep.waktuPanggang} Menit$porsiStr"
                        }
                        !resep.porsi.isNullOrBlank() -> resep.porsi
                        resep.id == null && resep.deskripsi.isNotBlank() -> "⏱️ ${resep.deskripsi}"
                        else -> ""
                    }
                    putExtra("EXTRA_WAKTU", durasiFormat)
                    putExtra("EXTRA_TENTANG", resep.tentang)
                }
                startActivity(intent)
            }
        )
        rvDisukai.adapter = adapterDisukai
        rvDisukai.scheduleLayoutAnimation()

        // Muat dari cache lokal terlebih dahulu
        val lokal = BakeryStorageManager.muatDaftarDisukai(requireContext())
        if (lokal.isNotEmpty() && daftarResepDisukai.isEmpty()) {
            daftarResepDisukai.addAll(lokal)
            adapterDisukai.notifyDataSetChanged()
        }

        muatResepDisukaiDariSupabase()

        return view
    }

    override fun onResume() {
        super.onResume()
        if (::adapterDisukai.isInitialized) {
            adapterDisukai.notifyDataSetChanged()
        }
        muatResepDisukaiDariSupabase()
    }

    private fun muatResepDisukaiDariSupabase() {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val ctx = context ?: return@launch
                val result = BakeryStorageManager.muatResepDisukaiDariSupabaseResult(ctx)
                result.onSuccess { dataDb ->
                    daftarResepDisukai.clear()
                    daftarResepDisukai.addAll(dataDb)
                    BakeryStorageManager.simpanDaftarDisukai(ctx, daftarResepDisukai)
                    if (::adapterDisukai.isInitialized) {
                        adapterDisukai.notifyDataSetChanged()
                    }
                }
            } catch (e: Exception) {
                Log.e("DISUKAI_FRAGMENT", "Gagal memuat resep disukai dari Supabase: ${e.message}")
            }
        }
    }
}
