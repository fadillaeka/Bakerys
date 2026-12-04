package com.example.bakerys

import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class NotifikasiBottomSheet : BottomSheetDialogFragment() {

    companion object {
        val listNotif = mutableListOf<String>()
        val listNotifModels = mutableListOf<NotifikasiModel>()

        // Fungsi penambah notifikasi sekaligus simpan ke Supabase
        fun tambahNotif(pesan: String, context: Context? = null) {
            if (!listNotif.contains(pesan)) {
                listNotif.add(0, pesan)
            }
            if (listNotifModels.none { it.pesan == pesan && !it.isRead }) {
                listNotifModels.add(0, NotifikasiModel(pesan = pesan, isRead = false))
            }
            BakeryStorageManager.simpanNotifikasiKeSupabase(pesan, context)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.dialog_notifikasi, container, false)

        val btnClose = view.findViewById<ImageView>(R.id.btnCloseNotif)
        val btnTandaiDibaca = view.findViewById<MaterialButton>(R.id.btnTandaiDibaca)
        val btnHapusSemua = view.findViewById<MaterialButton>(R.id.btnHapusSemuaNotif)
        val rvNotif = view.findViewById<RecyclerView>(R.id.rvNotifDialog)
        val tvEmptyNotif = view.findViewById<TextView>(R.id.tvEmptyNotif)

        btnClose?.setOnClickListener { dismiss() }

        // Sinkronkan listNotifModels dengan listNotif lokal jika ada tambahan dari luar
        for (pesan in listNotif) {
            if (listNotifModels.none { it.pesan == pesan }) {
                listNotifModels.add(NotifikasiModel(pesan = pesan, isRead = false))
            }
        }

        rvNotif?.layoutManager = LinearLayoutManager(requireContext())
        val adapter = SimpleNotifAdapter(listNotifModels)
        rvNotif?.adapter = adapter

        fun updateEmptyVisibility() {
            val empty = listNotifModels.isEmpty()
            tvEmptyNotif?.visibility = if (empty) View.VISIBLE else View.GONE
            rvNotif?.visibility = if (empty) View.GONE else View.VISIBLE
        }
        updateEmptyVisibility()

        // Muat notifikasi dari tabel notifikasi Supabase
        lifecycleScope.launch {
            try {
                val ctx = context ?: return@launch
                val notifSupabase = BakeryStorageManager.ambilNotifikasiDariSupabase(ctx)
                if (notifSupabase.isNotEmpty()) {
                    val dbModels = notifSupabase.map {
                        NotifikasiModel(
                            id = it.id,
                            pesan = it.pesan,
                            isRead = it.is_read
                        )
                    }
                    // Pertahankan notifikasi lokal baru yang belum ada di hasil DB, lalu gabungkan dengan data DB aktual
                    val dbMessages = dbModels.map { it.pesan }.toHashSet()
                    val localOnly = listNotifModels.filter { it.id == null && !dbMessages.contains(it.pesan) }

                    listNotifModels.clear()
                    listNotifModels.addAll(localOnly)
                    listNotifModels.addAll(dbModels)

                    listNotif.clear()
                    listNotif.addAll(listNotifModels.map { it.pesan })

                    adapter.notifyDataSetChanged()
                    updateEmptyVisibility()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("NOTIF_BS", "Gagal muat notifikasi: ${e.message}")
            }
        }

        // Aksi: Tandai semua notifikasi sudah dibaca (update is_read = true di tabel notifikasi)
        btnTandaiDibaca?.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            if (listNotifModels.isEmpty()) {
                Toast.makeText(ctx, "Tidak ada notifikasi.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            for (i in listNotifModels.indices) {
                listNotifModels[i] = listNotifModels[i].copy(isRead = true)
            }
            for (i in NotifikasiRepository.daftarNotifikasi.indices) {
                NotifikasiRepository.daftarNotifikasi[i] = NotifikasiRepository.daftarNotifikasi[i].copy(isRead = true)
            }
            adapter.notifyDataSetChanged()

            btnTandaiDibaca.isEnabled = false
            lifecycleScope.launch {
                try {
                    val ok = BakeryStorageManager.tandaiSemuaNotifikasiDibaca(ctx)
                    if (isAdded) {
                        Toast.makeText(
                            ctx,
                            if (ok) "Semua notifikasi ditandai sudah dibaca" else "Gagal memperbarui status notifikasi di server",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                } catch (e: CancellationException) {
                    throw e
                } finally {
                    if (isAdded) btnTandaiDibaca.isEnabled = true
                }
            }
        }

        // Aksi: Hapus semua notifikasi (delete dari tabel notifikasi + bersihkan UI)
        btnHapusSemua?.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            if (listNotifModels.isEmpty()) {
                Toast.makeText(ctx, "Daftar notifikasi sudah kosong.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            AlertDialog.Builder(ctx)
                .setTitle("Hapus Semua Notifikasi")
                .setMessage("Yakin ingin menghapus seluruh notifikasi Anda?")
                .setPositiveButton("Hapus") { _, _ ->
                    listNotifModels.clear()
                    listNotif.clear()
                    NotifikasiRepository.daftarNotifikasi.clear()
                    adapter.notifyDataSetChanged()
                    updateEmptyVisibility()

                    btnHapusSemua.isEnabled = false
                    lifecycleScope.launch {
                        try {
                            val ok = BakeryStorageManager.hapusSemuaNotifikasi(ctx)
                            if (isAdded) {
                                Toast.makeText(
                                    ctx,
                                    if (ok) "Semua notifikasi telah dihapus" else "Notifikasi lokal dihapus (gagal sinkron ke server)",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } finally {
                            if (isAdded) btnHapusSemua.isEnabled = true
                        }
                    }
                }
                .setNegativeButton("Batal", null)
                .show()
        }

        return view
    }

    override fun onStart() {
        super.onStart()
        val dialog = dialog as? BottomSheetDialog
        val bottomSheet = dialog?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        bottomSheet?.let {
            val behavior = BottomSheetBehavior.from(it)
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    class SimpleNotifAdapter(private val items: List<NotifikasiModel>) :
        RecyclerView.Adapter<SimpleNotifAdapter.ViewHolder>() {

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvNotifText: TextView? = view.findViewById(R.id.tvNotifText)
            val ivNotifIcon: ImageView? = view.findViewById(R.id.ivNotifIcon)
            val viewUnreadDot: View? = view.findViewById(R.id.viewUnreadDot)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_notifikasi, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            val pesan = item.pesan
            holder.tvNotifText?.text = pesan

            if (item.isRead) {
                holder.tvNotifText?.setTypeface(null, Typeface.NORMAL)
                holder.tvNotifText?.alpha = 0.72f
                holder.viewUnreadDot?.visibility = View.GONE
            } else {
                holder.tvNotifText?.setTypeface(null, Typeface.BOLD)
                holder.tvNotifText?.alpha = 1.0f
                holder.viewUnreadDot?.visibility = View.VISIBLE
            }

            if (pesan.contains("mengomentari", ignoreCase = true)) {
                holder.ivNotifIcon?.setImageResource(android.R.drawable.stat_notify_chat)
            } else if (pesan.contains("favorit", ignoreCase = true) || pesan.contains("menyimpan", ignoreCase = true)) {
                holder.ivNotifIcon?.setImageResource(android.R.drawable.btn_star_big_on)
            } else {
                holder.ivNotifIcon?.setImageResource(R.drawable.ic_heart_filled)
            }
        }

        override fun getItemCount(): Int = items.size
    }
}
