package com.example.bakerys

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.bakerys.databinding.FragmentProfilBinding
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

@OptIn(kotlinx.serialization.InternalSerializationApi::class)
class ProfilFragment : Fragment() {

    private var _binding: FragmentProfilBinding? = null
    private val binding get() = _binding!!

    private lateinit var sharedPreferences: SharedPreferences

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentProfilBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        sharedPreferences = requireActivity().getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)

        loadSavedPreferences()

        // 1. Listener Tombol Edit Profile dengan animasi geser (Slide)
        binding.btnEditProfile.setOnClickListener {
            parentFragmentManager.beginTransaction()
                .setCustomAnimations(
                    R.anim.slide_in_right,
                    R.anim.slide_out_left,
                    android.R.anim.slide_in_left,
                    android.R.anim.slide_out_right
                )
                .replace(R.id.fragment_container, EditProfileFragment())
                .addToBackStack(null)
                .commit()
        }

        // 2A. Listener Tombol Draft Postingan (Feed kuliner pengguna)
        binding.btnDraftPostingan.setOnClickListener {
            parentFragmentManager.beginTransaction()
                .setCustomAnimations(
                    R.anim.slide_in_right,
                    R.anim.slide_out_left,
                    android.R.anim.slide_in_left,
                    android.R.anim.slide_out_right
                )
                .replace(R.id.fragment_container, DraftFragment())
                .addToBackStack(null)
                .commit()
        }

        // 2B. Listener Tombol Draft Resep (Resep pengguna yang tersimpan)
        binding.btnDraftResep.setOnClickListener {
            val intent = Intent(requireContext(), DraftResepActivity::class.java)
            startActivity(intent)
            activity?.overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left)
        }

        // 3. Listener Tombol Disukai dengan animasi geser (Slide)
        binding.btnDisukai.setOnClickListener {
            parentFragmentManager.beginTransaction()
                .setCustomAnimations(
                    R.anim.slide_in_right,
                    R.anim.slide_out_left,
                    android.R.anim.slide_in_left,
                    android.R.anim.slide_out_right
                )
                .replace(R.id.fragment_container, DisukaiFragment())
                .addToBackStack(null)
                .commit()
        }

        // 3B. Listener Tombol Panel Moderator (Hanya untuk Admin: belanjasapi & wapa)
        val savedNameInit = sharedPreferences.getString("profile_name", "") ?: ""
        val savedRoleInit = sharedPreferences.getString("profile_role", "") ?: ""
        val isInitialAdmin = sharedPreferences.getBoolean("is_admin", false) ||
                             savedRoleInit.equals("admin", ignoreCase = true) ||
                             savedNameInit.equals("belanjasapi", ignoreCase = true) ||
                             savedNameInit.equals("wapa", ignoreCase = true)

        binding.btnModeratorPanel.visibility = if (isInitialAdmin) View.VISIBLE else View.GONE
        binding.dividerModerator.visibility = if (isInitialAdmin) View.VISIBLE else View.GONE

        binding.btnModeratorPanel.setOnClickListener {
            val currentName = sharedPreferences.getString("profile_name", "") ?: ""
            val currentRole = sharedPreferences.getString("profile_role", "") ?: ""
            val isAdmin = sharedPreferences.getBoolean("is_admin", false) ||
                          currentRole.equals("admin", ignoreCase = true) ||
                          currentName.equals("belanjasapi", ignoreCase = true) ||
                          currentName.equals("wapa", ignoreCase = true)

            if (isAdmin) {
                val intent = Intent(requireContext(), AdminActivity::class.java)
                startActivity(intent)
                activity?.overridePendingTransition(R.anim.slide_in_right, R.anim.slide_out_left)
            } else {
                Toast.makeText(requireContext(), "⚠️ Akses ditolak: Hanya admin (belanjasapi & wapa) yang dapat mengakses Panel Moderator!", Toast.LENGTH_LONG).show()
            }
        }

        // 4. Listener Log Out
        binding.btnLogout.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    SupabaseClient.instance.auth.signOut()
                } catch (e: Exception) {
                    // Ignore exception
                }
                context?.let { BakeryStorageManager.bersihkanCacheSesiLokal(it) }

                Toast.makeText(requireContext(), "Berhasil Log Out", Toast.LENGTH_SHORT).show()

                val currentActivity = activity ?: return@launch
                val intent = Intent(currentActivity, WelcomeActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                currentActivity.startActivity(intent)
                currentActivity.finish()
            }
        }

        // 5. Listener Preferensi Pemanggangan
        setupPreferensiListeners()
    }

    override fun onResume() {
        super.onResume()
        loadProfilUser()
    }

    private fun loadProfilUser() {
        val ctx = context ?: return
        val activeAuthId = try {
            SupabaseClient.instance.auth.currentUserOrNull()?.id
        } catch (_: Exception) {
            null
        }
        val savedUserId = sharedPreferences.getString("current_user_id", null)
        val sameUserPrefs = activeAuthId == null || savedUserId == activeAuthId

        val localNama = if (sameUserPrefs) sharedPreferences.getString("profile_name", null) else null
        val localFullName = if (sameUserPrefs) sharedPreferences.getString("profile_full_name", null) else null
        val localBio = if (sameUserPrefs) sharedPreferences.getString("profile_bio", null) else null
        val savedUriStr = if (sameUserPrefs) sharedPreferences.getString("profile_image_uri", null) else null

        if (!savedUriStr.isNullOrEmpty()) {
            ImageLoaderHelper.loadUserAvatar(
                imageView = binding.ivFotoProfil,
                fotoProfil = savedUriStr,
                userId = activeAuthId ?: savedUserId,
                username = localNama,
                fallbackResId = R.drawable.circle_user_round,
                isCurrentLoggedInUser = true
            )
        } else {
            binding.ivFotoProfil.setImageResource(R.drawable.circle_user_round)
        }

        if (!localNama.isNullOrEmpty()) {
            binding.tvNamaUser.text = localNama
        } else if (!localFullName.isNullOrEmpty()) {
            binding.tvNamaUser.text = localFullName
        }
        if (!localBio.isNullOrEmpty()) {
            binding.tvBioUser.text = localBio
        } else {
            binding.tvBioUser.text = "Selamat datang di Bakerys!"
        }

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                try {
                    SupabaseClient.instance.auth.awaitInitialization()
                } catch (_: Exception) {}

                val currentUser = SupabaseClient.instance.auth.currentUserOrNull()
                val userId = currentUser?.id ?: BakeryStorageManager.dapatkanUserId(ctx)
                val userEmailAuth = currentUser?.email ?: ""

                val metaUsername = currentUser?.userMetadata?.get("username")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() && it != "null" }
                val metaNamaLengkap = currentUser?.userMetadata?.get("nama_lengkap")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() && it != "null" }

                var result = SupabaseClient.instance.from("users")
                    .select {
                        filter {
                            eq("id", userId)
                        }
                    }.decodeList<JsonObject>()

                // Jika baris user belum ada di tabel `users`, sinkronkan sekarang
                if (result.isEmpty() && currentUser != null) {
                    val syncRes = BakeryStorageManager.sinkronkanUserKeTabelUsers(
                        context = ctx,
                        preferredUsername = localNama ?: metaUsername,
                        preferredNamaLengkap = localFullName ?: metaNamaLengkap,
                        explicitUserId = currentUser.id,
                        explicitEmail = userEmailAuth
                    )
                    if (syncRes.isSuccess) {
                        result = SupabaseClient.instance.from("users")
                            .select {
                                filter { eq("id", currentUser.id) }
                            }.decodeList<JsonObject>()
                    } else {
                        val syncErr = syncRes.exceptionOrNull()
                        android.util.Log.e("PROFIL_USER_SYNC", "Gagal sinkronisasi user ke tabel users: ${syncErr?.message}", syncErr)
                    }
                }

                var username = metaUsername
                    ?: metaNamaLengkap
                    ?: localNama?.takeIf { it.isNotBlank() }
                    ?: localFullName?.takeIf { it.isNotBlank() }
                    ?: userEmailAuth.substringBefore("@").ifBlank { "Baker" }
                var bioText = localBio?.takeIf { it.isNotBlank() } ?: "Selamat datang di Bakerys!"

                if (result.isNotEmpty()) {
                    val userObj = result.first()

                    val dbUsername = userObj["username"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                    val dbNamaLengkap = userObj["nama_lengkap"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

                    if (!dbUsername.isNullOrEmpty()) {
                        username = dbUsername
                    } else if (!dbNamaLengkap.isNullOrEmpty()) {
                        username = dbNamaLengkap
                    }

                    val dbBio = userObj["bio"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                    bioText = dbBio ?: "Selamat datang di Bakerys!"

                    val dbRole = userObj["role"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" } ?: "user"
                    val isAdmin = dbRole.equals("admin", ignoreCase = true) ||
                                  username.equals("belanjasapi", ignoreCase = true) ||
                                  username.equals("wapa", ignoreCase = true)

                    val dbFoto = userObj["foto_profil"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

                    val editor = sharedPreferences.edit()
                        .putBoolean("is_admin", isAdmin)
                        .putString("profile_role", dbRole)
                        .putString("current_user_id", userId)
                        .putString("profile_name", username)
                        .putString("profile_bio", dbBio ?: "")
                    if (!dbNamaLengkap.isNullOrEmpty()) {
                        editor.putString("profile_full_name", dbNamaLengkap)
                    }
                    if (!dbFoto.isNullOrEmpty()) {
                        editor.putString("profile_image_uri", dbFoto)
                    } else {
                        editor.remove("profile_image_uri")
                    }
                    editor.apply()

                    if (_binding != null) {
                        binding.btnModeratorPanel.visibility = if (isAdmin) View.VISIBLE else View.GONE
                        binding.dividerModerator.visibility = if (isAdmin) View.VISIBLE else View.GONE
                        ImageLoaderHelper.loadUserAvatar(
                            imageView = binding.ivFotoProfil,
                            fotoProfil = dbFoto,
                            userId = userId,
                            username = dbUsername ?: username,
                            fallbackResId = R.drawable.circle_user_round,
                            isCurrentLoggedInUser = true
                        )
                    }

                    val dbSatuan = userObj["satuan_pengukuran"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                    if (!dbSatuan.isNullOrEmpty()) {
                        sharedPreferences.edit().putString("unit_preference", dbSatuan).apply()
                        if (_binding != null) {
                            if (dbSatuan == "imperial") {
                                setOptionSelected(binding.btnImperial, binding.tvImperial, binding.btnMetric, binding.tvMetric)
                            } else {
                                setOptionSelected(binding.btnMetric, binding.tvMetric, binding.btnImperial, binding.tvImperial)
                            }
                        }
                    }
                }

                if (_binding != null) {
                    binding.tvNamaUser.text = username
                    binding.tvBioUser.text = bioText
                }

                // Sinkronkan jumlah resep terunggah & draft aktual dari Supabase
                val (uploadedCount, draftCount) = BakeryStorageManager.ambilStatistikProfil(userId)
                if (_binding != null) {
                    binding.tvJumlahTerunggah.text = uploadedCount.toString()
                    binding.tvJumlahDraft.text = draftCount.toString()
                }

            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("BAKERYS_DEBUG", "Error load profil: ${e.message}")
            }
        }
    }

    private fun setupPreferensiListeners() {
        binding.btnMetric.setOnClickListener {
            animasiMembal(it)
            setOptionSelected(binding.btnMetric, binding.tvMetric, binding.btnImperial, binding.tvImperial)
            savePreference("unit_preference", "metric")
            Toast.makeText(requireContext(), "Satuan diubah ke Metric (Gram/ml)", Toast.LENGTH_SHORT).show()
        }

        binding.btnImperial.setOnClickListener {
            animasiMembal(it)
            setOptionSelected(binding.btnImperial, binding.tvImperial, binding.btnMetric, binding.tvMetric)
            savePreference("unit_preference", "imperial")
            Toast.makeText(requireContext(), "Satuan diubah ke Sendok (Cangkir/ons)", Toast.LENGTH_SHORT).show()
        }
    }

    private fun animasiMembal(view: View) {
        view.animate()
            .scaleX(0.93f)
            .scaleY(0.93f)
            .setDuration(90)
            .withEndAction {
                view.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(90)
                    .start()
            }
            .start()
    }

    private fun loadSavedPreferences() {
        val savedUnit = sharedPreferences.getString("unit_preference", "metric")
        if (savedUnit == "imperial") {
            setOptionSelected(binding.btnImperial, binding.tvImperial, binding.btnMetric, binding.tvMetric)
        } else {
            setOptionSelected(binding.btnMetric, binding.tvMetric, binding.btnImperial, binding.tvImperial)
        }
    }

    private fun savePreference(key: String, value: String) {
        sharedPreferences.edit().putString(key, value).apply()
        BakeryStorageManager.simpanPreferensiKeSupabase(requireContext(), key, value)
    }

    private fun setOptionSelected(
        selectedBtn: LinearLayout,
        selectedTv: TextView,
        unselectedBtn: LinearLayout,
        unselectedTv: TextView
    ) {
        selectedBtn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#802C3E"))
        selectedTv.setTextColor(Color.WHITE)
        selectedTv.setTypeface(null, Typeface.BOLD)

        unselectedBtn.backgroundTintList = null
        unselectedTv.setTextColor(Color.parseColor("#802C3E"))
        unselectedTv.setTypeface(null, Typeface.NORMAL)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}