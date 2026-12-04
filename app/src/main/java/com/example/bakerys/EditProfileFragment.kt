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
import java.io.File
import java.io.FileOutputStream

class EditProfileFragment : Fragment() {

    private var _binding: ActivityEditProfileBinding? = null
    private val binding get() = _binding!!
    private var imageUri: Uri? = null
    private var compressJob: Job? = null

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val ctx = context ?: return@registerForActivityResult
            imageUri = uri
            binding.ivFotoProfil.setImageURI(uri)
            compressJob?.cancel()
            compressJob = viewLifecycleOwner.lifecycleScope.launch {
                val compressed = BakeryStorageManager.kompresDanSimpanGambar(ctx, uri, "profile_image.jpg")
                if (compressed != null) {
                    imageUri = compressed
                    if (_binding != null) binding.ivFotoProfil.setImageURI(compressed)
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
        val sharedPref = requireContext().getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
        val savedUriStr = sharedPref.getString("profile_image_uri", null)
        if (!savedUriStr.isNullOrEmpty()) {
            try {
                val uri = Uri.parse(savedUriStr)
                imageUri = uri
                binding.ivFotoProfil.setImageURI(uri)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun saveImageToInternalStorage(uri: Uri): Uri? {
        return try {
            val context = requireContext()
            val inputStream = context.contentResolver.openInputStream(uri) ?: return null
            val file = File(context.filesDir, "profile_image.jpg")
            val outputStream = FileOutputStream(file)
            inputStream.copyTo(outputStream)
            inputStream.close()
            outputStream.close()
            Uri.fromFile(file)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun loadProfileData() {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val currentUser = SupabaseClient.instance.auth.currentUserOrNull()
                val userId = currentUser?.id ?: BakeryStorageManager.dapatkanUserId(requireContext())

                val result = SupabaseClient.instance.from("users")
                    .select { filter { eq("id", userId) } }
                    .decodeList<JsonObject>()

                if (result.isNotEmpty()) {
                    val userObj = result.first()
                    val namaLengkap = userObj["nama_lengkap"]?.jsonPrimitive?.contentOrNull?.takeIf { it != "null" } ?: ""
                    val username = userObj["username"]?.jsonPrimitive?.contentOrNull?.takeIf { it != "null" } ?: ""
                    val bio = userObj["bio"]?.jsonPrimitive?.contentOrNull?.takeIf { it != "null" } ?: ""
                    val foto = userObj["foto_profil"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

                    binding.etNamaLengkap.setText(namaLengkap)
                    binding.etUsername.setText(username)
                    binding.etBio.setText(bio)

                    if (!foto.isNullOrEmpty() && imageUri == null) {
                        try {
                            val uri = Uri.parse(foto)
                            imageUri = uri
                            binding.ivFotoProfil.setImageURI(uri)
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                } else {
                    binding.etUsername.setText(currentUser?.email?.substringBefore("@") ?: "")
                }

                binding.etEmail.setText(currentUser?.email ?: "")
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
        val bioBaru = binding.etBio.text.toString().trim()

        if (usernameBaru.isEmpty()) {
            usernameBaru = if (fullNameBaru.isNotEmpty()) fullNameBaru else "Baker"
        }

        // Simpan ke Supabase DB (tunggu kompresi foto jika masih berjalan)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                compressJob?.join()

                val ctx = requireContext()
                // Simpan ke SharedPreferences Lokal (Instan)
                val sharedPref = ctx.getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
                val editor = sharedPref.edit()
                editor.putString("profile_name", usernameBaru)
                editor.putString("profile_bio", bioBaru)
                if (imageUri != null) {
                    editor.putString("profile_image_uri", imageUri.toString())
                }
                editor.apply()

                val currentUser = SupabaseClient.instance.auth.currentUserOrNull()
                val userId = currentUser?.id ?: BakeryStorageManager.dapatkanUserId(ctx)
                val updatedData = buildJsonObject {
                    put("nama_lengkap", fullNameBaru)
                    put("username", usernameBaru)
                    put("bio", bioBaru)
                    if (imageUri != null) {
                        put("foto_profil", imageUri.toString())
                    }
                }
                SupabaseClient.instance.from("users").update(updatedData) {
                    filter { eq("id", userId) }
                }

                Toast.makeText(ctx, "Profil berhasil diperbarui!", Toast.LENGTH_SHORT).show()
                parentFragmentManager.popBackStack()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("EDIT_PROFILE_ERROR", "Error: ${e.message}")
                if (isAdded) {
                    Toast.makeText(requireContext(), "Gagal memperbarui profil: ${e.message}", Toast.LENGTH_SHORT).show()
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
