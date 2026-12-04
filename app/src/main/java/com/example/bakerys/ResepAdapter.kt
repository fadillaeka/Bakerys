@file:OptIn(
    io.github.jan.supabase.annotations.SupabaseExperimental::class,
    kotlinx.serialization.InternalSerializationApi::class
)
package com.example.bakerys

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.OptIn
import kotlinx.serialization.InternalSerializationApi

class ResepAdapter(private val listResep: List<ResepModel>) :
    RecyclerView.Adapter<ResepAdapter.ViewHolder>() {

    private val inFlightLikeKeys = HashSet<String>()

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val imgKue: ImageView? = itemView.findViewById(R.id.imgKue)
        val btnFavorite: ImageView? = itemView.findViewById(R.id.btnFavorite)
        val cardLikeBadge: View? = itemView.findViewById(R.id.cardLikeBadge)
        val tvLikeCountCard: TextView? = itemView.findViewById(R.id.tvLikeCountCard)
        val tvJudulKue: TextView? = itemView.findViewById(R.id.tvJudulKue)
        val tvWaktuLevel: TextView? = itemView.findViewById(R.id.tvWaktuLevel)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_resipe_card, parent, false)
        return ViewHolder(view)
    }

    @OptIn(InternalSerializationApi::class)
    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = listResep[position]

        holder.tvJudulKue?.text = item.judul
        if (item.deskripsi.isNotBlank()) {
            holder.tvWaktuLevel?.visibility = View.VISIBLE
            holder.tvWaktuLevel?.text = item.deskripsi
        } else {
            holder.tvWaktuLevel?.visibility = View.GONE
        }

        // Pasang gambar kue secara dinamik dengan pengamanan SecurityException
        var gambarBerhasil = false
        val targetUriStr = item.fotoUrl ?: item.imageUri?.toString()
        if (!targetUriStr.isNullOrEmpty()) {
            try {
                holder.imgKue?.setImageURI(Uri.parse(targetUriStr))
                if (holder.imgKue?.drawable != null) {
                    gambarBerhasil = true
                }
            } catch (e: Exception) {
                gambarBerhasil = false
            }
        }
        if (!gambarBerhasil) {
            val resId = if (item.gambar != null && item.gambar != 0 && item.gambar != R.drawable.dubai) {
                item.gambar
            } else {
                dapatkanGambarResepSesuai(item.judul, item.gambar)
            }
            holder.imgKue?.setImageResource(resId)
        }

        // Animasi kartu resep muncul halus saat di-scroll
        holder.itemView.alpha = 0f
        holder.itemView.scaleX = 0.94f
        holder.itemView.scaleY = 0.94f
        holder.itemView.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(300)
            .start()

        // Sinkronkan status favorit awal dari DisukaiFragment atau server summary
        val inDisukai = DisukaiFragment.daftarResepDisukai.any {
            it.judul.equals(item.judul, ignoreCase = true) || (it.id != null && it.id == item.id)
        }
        if (inDisukai) {
            item.isFavorite = true
            if (item.likeCount == 0) item.likeCount = 1
        }
        updateLikeDisplay(holder, item)

        // --- AKSI KLIK TOMBOL FAVORIT / LIKE (SINKRON TABEL: suka & resep_disukai) ---
        val likeClickListener = View.OnClickListener {
            val likeKey = item.id?.toString() ?: item.judul.trim().lowercase()
            if (!inFlightLikeKeys.add(likeKey)) return@OnClickListener

            holder.btnFavorite?.let { animasiMembal(it) }
            val nextLiked = !item.isFavorite
            item.isFavorite = nextLiked
            item.isDisukai = nextLiked
            item.likeCount = if (nextLiked) {
                item.likeCount + 1
            } else {
                (item.likeCount - 1).coerceAtLeast(0)
            }

            val context = holder.itemView.context
            if (nextLiked) {
                DisukaiFragment.tambahKeDisukai(item)
                Toast.makeText(context, "${item.judul} ditambahkan ke Disukai", Toast.LENGTH_SHORT).show()
            } else {
                DisukaiFragment.daftarResepDisukai.removeAll {
                    it.judul.equals(item.judul, ignoreCase = true) || (item.id != null && it.id == item.id)
                }
                Toast.makeText(context, "${item.judul} dihapus dari Disukai", Toast.LENGTH_SHORT).show()
            }

            BakeryStorageManager.simpanDaftarDisukai(context, DisukaiFragment.daftarResepDisukai)
            updateLikeDisplay(holder, item)

            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val resepId = item.id ?: BakeryStorageManager.cariAtauBuatResep(
                        judul = item.judul,
                        deskripsi = item.tentang,
                        gambarUrl = item.fotoUrl,
                        context = context
                    )?.also { item.id = it }

                    if (resepId == null || resepId <= 0L) return@launch

                    val result = BakeryStorageManager.toggleSukaResep(context, resepId, nextLiked)
                    result.onSuccess { serverCount ->
                        val resolvedCount = if (nextLiked && serverCount <= 0) 1 else serverCount
                        item.likeCount = resolvedCount
                        (context as? Activity)?.runOnUiThread {
                            val pos = holder.adapterPosition
                            if (pos != RecyclerView.NO_POSITION && listResep.getOrNull(pos) === item) {
                                holder.tvLikeCountCard?.text = resolvedCount.toString()
                            }
                        }
                    }
                } finally {
                    (context as? Activity)?.runOnUiThread {
                        inFlightLikeKeys.remove(likeKey)
                    } ?: run {
                        inFlightLikeKeys.remove(likeKey)
                    }
                }
            }
        }
        holder.btnFavorite?.setOnClickListener(likeClickListener)
        holder.cardLikeBadge?.setOnClickListener(likeClickListener)

        // --- AKSI KLIK KARTU UNTUK MEMBUKA DETAIL RESEP ---
        holder.itemView.setOnClickListener {
            val context = holder.itemView.context
            val intent = Intent(context, DetailResepActivity::class.java).apply {
                putExtra("EXTRA_JUDUL", item.judul)
                val resGambar = if (item.gambar != null && item.gambar != 0 && item.gambar != R.drawable.dubai) {
                    item.gambar
                } else {
                    dapatkanGambarResepSesuai(item.judul, item.gambar)
                }
                putExtra("EXTRA_GAMBAR", resGambar)
                putExtra("EXTRA_FOTO_URL", item.fotoUrl ?: item.imageUri?.toString())
                if (item.id != null) {
                    putExtra("EXTRA_RESEP_ID", item.id)
                }

                val durasiFormat = when {
                    item.waktuPanggang != null && item.waktuPanggang > 0 -> {
                        val porsiStr = if (!item.porsi.isNullOrBlank()) " • ${item.porsi}" else ""
                        "⏱️ ${item.waktuPanggang} Menit$porsiStr"
                    }
                    !item.porsi.isNullOrBlank() -> item.porsi
                    item.id == null && item.deskripsi.isNotBlank() -> "⏱️ ${item.deskripsi}"
                    else -> ""
                }
                putExtra("EXTRA_WAKTU", durasiFormat)
                putExtra("EXTRA_TENTANG", item.tentang)
            }
            context.startActivity(intent)
        }
    }

    override fun getItemCount(): Int = listResep.size

    private fun animasiMembal(view: View) {
        view.animate()
            .scaleX(1.3f)
            .scaleY(1.3f)
            .setDuration(120)
            .withEndAction {
                view.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(120)
                    .start()
            }
            .start()
    }

    private fun updateLikeDisplay(holder: ViewHolder, item: ResepModel) {
        val imageView = holder.btnFavorite
        if (item.isFavorite) {
            imageView?.setImageResource(R.drawable.ic_heart_filled)
            imageView?.imageTintList = ColorStateList.valueOf(Color.parseColor("#FF3B30"))
        } else {
            imageView?.setImageResource(R.drawable.ic_heart_outline)
            imageView?.imageTintList = ColorStateList.valueOf(Color.parseColor("#802C3E"))
        }
        holder.tvLikeCountCard?.text = item.likeCount.toString()
    }
}
