@file:OptIn(
    io.github.jan.supabase.annotations.SupabaseExperimental::class,
    kotlinx.serialization.InternalSerializationApi::class
)
package com.example.bakerys

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.bakerys.databinding.ActivityEditProfileBinding
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class EditProfileFragment : Fragment() {

    private var _binding: ActivityEditProfileBinding? = null
    private val binding get() = _binding!!
    private var imageUri: Uri? = null
    private var persistentFotoStr: String? = null
    private var hasNewPhotoSelected = false
    private var compressJob: Job? = null

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val ctx = context ?: return@registerForActivityResult
            val userId = BakeryStorageManager.dapatkanUserId(ctx)
            imageUri = uri
            hasNewPhotoSelected = true
            binding.ivFotoProfil.setImageURI(uri)
            compressJob?.cancel()
            compressJob = viewLifecycleOwner.lifecycleScope.launch {
                val (localUri, remoteOrDataUri) = BakeryStorageManager.siapkanGambarPersisten(
                    context = ctx,
                    uri = uri,
                    folder = "avatars",
                    fileName = "profile_${userId}.jpg",
                    isAvatar = true
                )
                if (localUri != null) {
                    imageUri = localUri
                    if (_binding != null) binding.ivFotoProfil.setImageURI(localUri)
                }
                if (!remoteOrDataUri.isNullOrBlank()) {
                    persistentFotoStr = remoteOrDataUri
                }
                if (isAdded) Toast.makeText(ctx, "Foto berhasil dipilih!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = ActivityEditProfileBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        loadSavedProfileImage()
        loadProfileData()

        binding.btnKembali.setOnClickListener {
            parentFragmentManager.popBackStack()
        }

        binding.btnUbahFoto.setOnClickListener { pickImageLauncher.launch("image/*") }
        binding.cardUbahFoto.setOnClickListener { pickImageLauncher.launch("image/*") }
        binding.btnSimpan.setOnClickListener { simpanPerubahanProfil() }
    }

    private fun loadSavedProfileImage() {
        val ctx = context ?: return
        val sharedPref = ctx.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
        val userId = BakeryStorageManager.dapatkanUserId(ctx)
        val savedUserId = sharedPref.getString("current_user_id", null)
        val sameUser = savedUserId == userId
        val savedUriStr = if (sameUser) sharedPref.getString("profile_image_uri", null) else null
        val savedName = if (sameUser) sharedPref.getString("profile_name", null) else null
        val savedFullName = if (sameUser) sharedPref.getString("profile_full_name", null) else null
        val savedEmail = if (sameUser) sharedPref.getString("profile_email", null) else null
        val savedBio = if (sameUser) sharedPref.getString("profile_bio", null) else null

        if (binding.etNamaLengkap.text.isNullOrEmpty() && !savedFullName.isNullOrEmpty()) {
            binding.etNamaLengkap.setText(savedFullName)
        }
        if (binding.etUsername.text.isNullOrEmpty() && !savedName.isNullOrEmpty()) {
            binding.etUsername.setText(savedName)
        }
        if (binding.etEmail.text.isNullOrEmpty() && !savedEmail.isNullOrEmpty()) {
            binding.etEmail.setText(savedEmail)
        }
        if (binding.etBio.text.isNullOrEmpty() && !savedBio.isNullOrEmpty()) {
            binding.etBio.setText(savedBio)
        }

        if (!savedUriStr.isNullOrEmpty()) {
            persistentFotoStr = savedUriStr
            ImageLoaderHelper.loadUserAvatar(
                imageView = binding.ivFotoProfil,
                fotoProfil = savedUriStr,
                userId = userId,
                username = savedName,
                fallbackResId = R.drawable.circle_user_round,
                isCurrentLoggedInUser = true
            )
        }
    }

    private fun loadProfileData() {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val ctx = context ?: return@launch
                try {
                    SupabaseClient.instance.auth.awaitInitialization()
                } catch (_: Exception) {}

                val currentUser = SupabaseClient.instance.auth.currentUserOrNull()
                val userId = currentUser?.id ?: BakeryStorageManager.dapatkanUserId(ctx)

                var result = SupabaseClient.instance.from("users")
                    .select { filter { eq("id", userId) } }
                    .decodeList<JsonObject>()

                if (result.isEmpty() && currentUser != null) {
                    val syncRes = BakeryStorageManager.sinkronkanUserKeTabelUsers(ctx)
                    if (syncRes.isSuccess) {
                        result = SupabaseClient.instance.from("users")
                            .select { filter { eq("id", userId) } }
                            .decodeList<JsonObject>()
                    }
                }

                if (_binding == null) return@launch

                var emailDariDb: String? = null
                if (result.isNotEmpty()) {
                    val userObj = result.first()
                    val namaLengkap = userObj["nama_lengkap"]?.jsonPrimitive?.contentOrNull?.takeIf { it != "null" } ?: ""
                    val username = userObj["username"]?.jsonPrimitive?.contentOrNull?.takeIf { it != "null" } ?: ""
                    val bio = userObj["bio"]?.jsonPrimitive?.contentOrNull?.takeIf { it != "null" } ?: ""
                    val foto = userObj["foto_profil"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
                    emailDariDb = userObj["email"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

                    binding.etNamaLengkap.setText(namaLengkap)
                    binding.etUsername.setText(username)
                    binding.etBio.setText(bio)

                    if (!emailDariDb.isNullOrEmpty()) {
                        ctx.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
                            .edit()
                            .putString("profile_email", emailDariDb)
                            .apply()
                    }

                    if (!foto.isNullOrEmpty() && !hasNewPhotoSelected) {
                        persistentFotoStr = foto
                        ImageLoaderHelper.loadUserAvatar(
                            imageView = binding.ivFotoProfil,
                            fotoProfil = foto,
                            userId = userId,
                            username = username,
                            fallbackResId = R.drawable.circle_user_round,
                            isCurrentLoggedInUser = true
                        )
                    }
                } else {
                    val metaUsername = currentUser?.userMetadata?.get("username")?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.isNotBlank() && it != "null" }
                    val metaNama = currentUser?.userMetadata?.get("nama_lengkap")?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.isNotBlank() && it != "null" }
                    binding.etNamaLengkap.setText(metaNama ?: metaUsername ?: "")
                    binding.etUsername.setText(metaUsername ?: currentUser?.email?.substringBefore("@") ?: "")
                }

                // Prioritaskan email terbaru dari tabel public.users (jangan ditimpa email lama dari Auth)
                val emailDisplay = emailDariDb
                    ?: ctx.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
                        .getString("profile_email", null)
                        ?.takeIf { it.isNotBlank() }
                    ?: currentUser?.email
                    ?: ""
                binding.etEmail.setText(emailDisplay)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("EDIT_PROFILE_LOAD", "Error: ${e.message}")
            }
        }
    }

    private fun simpanPerubahanProfil() {
        if (!binding.btnSimpan.isEnabled) return
        binding.btnSimpan.isEnabled = false
        binding.btnSimpan.text = "Menyimpan..."

        val fullNameBaru = binding.etNamaLengkap.text.toString().trim()
        var usernameBaru = binding.etUsername.text.toString().trim()
        val emailBaru = binding.etEmail.text.toString().trim()
        val bioBaru = binding.etBio.text.toString().trim()

        if (usernameBaru.isEmpty()) {
            usernameBaru = if (fullNameBaru.isNotEmpty()) fullNameBaru else "Baker"
        }

        // Simpan ke Supabase DB (tunggu kompresi & upload/encode foto jika masih berjalan)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                compressJob?.join()

                val ctx = requireContext()
                try {
                    SupabaseClient.instance.auth.awaitInitialization()
                } catch (_: Exception) {}

                val currentUser = SupabaseClient.instance.auth.currentUserOrNull()
                val savedId = ctx.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
                    .getString("current_user_id", null)
                val userId = currentUser?.id ?: savedId
                    ?: throw IllegalStateException("Sesi login tidak ditemukan. Silakan login ulang.")
                val emailLama = ctx.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
                    .getString("profile_email", null)
                    ?.takeIf { it.isNotBlank() }
                    ?: currentUser?.email.orEmpty()
                val emailUntukDb = emailBaru.ifEmpty { emailLama }

                // Pastikan baris user sudah ada di tabel `users` sebelum update
                val syncRes = BakeryStorageManager.sinkronkanUserKeTabelUsers(
                    context = ctx,
                    preferredUsername = usernameBaru,
                    preferredNamaLengkap = fullNameBaru.ifEmpty { usernameBaru },
                    explicitUserId = userId,
                    explicitEmail = emailUntukDb
                )
                if (syncRes.isFailure) {
                    throw syncRes.exceptionOrNull()
                        ?: IllegalStateException("Gagal menyinkronkan profil ke tabel users.")
                }

                var fotoFinalUntukDb = if (hasNewPhotoSelected) {
                    persistentFotoStr ?: imageUri?.toString()
                } else {
                    persistentFotoStr
                }

                fun buildUpdatePayload(fotoStr: String?, includePhoto: Boolean): JsonObject = buildJsonObject {
                    put("nama_lengkap", fullNameBaru.ifEmpty { usernameBaru })
                    put("username", usernameBaru)
                    put("bio", bioBaru)
                    if (emailBaru.isNotEmpty()) {
                        put("email", emailBaru)
                    }
                    if (includePhoto && !fotoStr.isNullOrBlank()) {
                        put("foto_profil", fotoStr)
                    }
                }

                var updatedRows = try {
                    SupabaseClient.instance.from("users").update(
                        buildUpdatePayload(fotoFinalUntukDb, includePhoto = hasNewPhotoSelected)
                    ) {
                        filter { eq("id", userId) }
                        select()
                    }.decodeList<JsonObject>()
                } catch (eTooLong: Exception) {
                    if (BakeryStorageManager.isValueTooLongError(eTooLong) && hasNewPhotoSelected && imageUri != null) {
                        fotoFinalUntukDb = imageUri.toString()
                        SupabaseClient.instance.from("users").update(
                            buildUpdatePayload(fotoFinalUntukDb, includePhoto = true)
                        ) {
                            filter { eq("id", userId) }
                            select()
                        }.decodeList<JsonObject>()
                    } else {
                        throw eTooLong
                    }
                }

                if (updatedRows.isEmpty() && emailLama.isNotEmpty()) {
                    updatedRows = SupabaseClient.instance.from("users").update(
                        buildUpdatePayload(fotoFinalUntukDb, includePhoto = hasNewPhotoSelected)
                    ) {
                        filter { eq("email", emailLama) }
                        select()
                    }.decodeList<JsonObject>()
                }

                // Jika 0 baris ter-update (misal baris belum ada), lakukan upsert penuh
                if (updatedRows.isEmpty()) {
                    val upsertPayload = buildJsonObject {
                        put("id", userId)
                        put("email", emailUntukDb.ifEmpty { "${userId.take(8)}@bakerys.local" })
                        put("nama_lengkap", fullNameBaru.ifEmpty { usernameBaru })
                        put("username", usernameBaru)
                        put("bio", bioBaru)
                        put("password", "supabase_auth_managed")
                        put("role", "user")
                        put("satuan_pengukuran", "metric")
                        if (!fotoFinalUntukDb.isNullOrBlank()) {
                            put("foto_profil", fotoFinalUntukDb)
                        }
                    }
                    updatedRows = SupabaseClient.instance.from("users").upsert(upsertPayload) {
                        onConflict = "id"
                        select()
                    }.decodeList<JsonObject>()
                }

                if (updatedRows.isEmpty()) {
                    throw IllegalStateException("Perubahan profil tidak tersimpan di database (0 baris ter-update).")
                }

                // Update email di Supabase Auth pada blok try-catch terpisah agar status pending verifikasi Auth tidak membatalkan perubahan DB
                if (emailBaru.isNotEmpty() && !emailBaru.equals(currentUser?.email, ignoreCase = true)) {
                    try {
                        SupabaseClient.instance.auth.updateUser {
                            email = emailBaru
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (eAuth: Exception) {
                        android.util.Log.w("EDIT_PROFILE_AUTH", "Update email Auth tertunda/gagal (DB sudah tersimpan): ${eAuth.message}")
                    }
                }

                // Simpan ke SharedPreferences Lokal
                val sharedPref = ctx.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
                val editor = sharedPref.edit()
                    .putString("current_user_id", userId)
                    .putString("profile_name", usernameBaru)
                    .putString("profile_full_name", fullNameBaru.ifEmpty { usernameBaru })
                    .putString("profile_bio", bioBaru)
                if (emailBaru.isNotEmpty()) {
                    editor.putString("profile_email", emailBaru)
                }
                val fotoSimpanLokal = fotoFinalUntukDb ?: imageUri?.toString()
                if (!fotoSimpanLokal.isNullOrBlank()) {
                    editor.putString("profile_image_uri", fotoSimpanLokal)
                    ImageLoaderHelper.invalidateKey(fotoSimpanLokal)
                }
                editor.apply()

                Toast.makeText(ctx, "Profil berhasil diperbarui!", Toast.LENGTH_SHORT).show()
                parentFragmentManager.popBackStack()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("EDIT_PROFILE_ERROR", "Error: ${e.message}", e)
                if (isAdded) {
                    val msgLower = e.message?.lowercase().orEmpty()
                    val pesan = if (msgLower.contains("username") && (msgLower.contains("23505") || msgLower.contains("duplicate") || msgLower.contains("unique"))) {
                        "Username '$usernameBaru' sudah digunakan pengguna lain. Silakan pilih username lain."
                    } else {
                        "Gagal memperbarui profil: ${e.message}"
                    }
                    Toast.makeText(requireContext(), pesan, Toast.LENGTH_LONG).show()
                }
            } finally {
                if (_binding != null) {
                    binding.btnSimpan.isEnabled = true
                    binding.btnSimpan.text = "Simpan Perubahan"
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
