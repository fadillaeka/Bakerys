package com.example.bakerys

import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import android.util.Log
import android.util.Patterns
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.bakerys.databinding.ActivityRegisterBinding
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@kotlinx.serialization.InternalSerializationApi
class RegisterActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRegisterBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRegisterBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Event saat tombol Daftar diklik
        binding.btnDaftarSubmit.setOnClickListener {
            if (!binding.btnDaftarSubmit.isEnabled) return@setOnClickListener

            val email = binding.etEmailReg.text.toString().trim()
            val password = binding.etPasswordReg.text.toString().trim()
            val confirmPassword = binding.etConfirmPasswordReg.text.toString().trim()
            val username = binding.etUsernameReg.text.toString().trim()

            if (username.isEmpty() || email.isEmpty() || password.isEmpty() || confirmPassword.isEmpty()) {
                Toast.makeText(this, "Semua field wajib diisi!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
                binding.etEmailReg.error = "Format email tidak valid"
                binding.etEmailReg.requestFocus()
                Toast.makeText(this, "Masukkan alamat email yang valid!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (password.length < 6) {
                binding.etPasswordReg.error = "Minimal 6 karakter"
                binding.etPasswordReg.requestFocus()
                Toast.makeText(this, "Password minimal 6 karakter!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (password != confirmPassword) {
                binding.etConfirmPasswordReg.error = "Konfirmasi password tidak cocok"
                binding.etConfirmPasswordReg.requestFocus()
                Toast.makeText(this, "Konfirmasi password tidak cocok!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            binding.btnDaftarSubmit.isEnabled = false
            binding.btnDaftarSubmit.text = "Mendaftar..."
            daftarAkun(email, password, username)
        }
    }

    private fun resetTombolDaftar() {
        binding.btnDaftarSubmit.isEnabled = true
        binding.btnDaftarSubmit.text = "Daftar"
    }

    private fun tampilkanErrorRegistrasi(judul: String, pesan: String) {
        Toast.makeText(this, pesan, Toast.LENGTH_LONG).show()
        if (!isFinishing && !isDestroyed) {
            AlertDialog.Builder(this)
                .setTitle(judul)
                .setMessage(pesan)
                .setPositiveButton("OK", null)
                .show()
        }
    }

    private fun daftarAkun(emailInput: String, passwordInput: String, usernameInput: String) {
        lifecycleScope.launch {
            try {
                // Bersihkan sisa sesi & cache akun lama terlebih dahulu
                BakeryStorageManager.bersihkanCacheSesiLokal(this@RegisterActivity)

                // 1. Sign Up ke Supabase Auth (simpan juga username & nama_lengkap di user_metadata)
                var userId: String? = null
                try {
                    val signUpResult = SupabaseClient.instance.auth.signUpWith(Email) {
                        email = emailInput
                        password = passwordInput
                        data = buildJsonObject {
                            put("username", usernameInput)
                            put("nama_lengkap", usernameInput)
                        }
                    }
                    userId = SupabaseClient.instance.auth.currentUserOrNull()?.id ?: signUpResult?.id
                } catch (eSignUp: Exception) {
                    val msg = eSignUp.message?.lowercase().orEmpty()
                    if (msg.contains("already registered") || msg.contains("already exists")) {
                        // Cek apakah akun auth sudah ada namun baris public.users belum pernah tersimpan
                        val recoveredUserId = try {
                            SupabaseClient.instance.auth.signInWith(Email) {
                                email = emailInput
                                password = passwordInput
                            }
                            SupabaseClient.instance.auth.currentUserOrNull()?.id
                        } catch (_: Exception) {
                            null
                        }
                        if (!recoveredUserId.isNullOrEmpty()) {
                            val existingProfile = try {
                                SupabaseClient.instance.from("users")
                                    .select(Columns.list("id")) {
                                        filter { eq("id", recoveredUserId) }
                                        limit(1)
                                    }.decodeList<JsonObject>()
                            } catch (_: Exception) {
                                emptyList()
                            }
                            if (existingProfile.isEmpty()) {
                                userId = recoveredUserId
                            } else {
                                try { SupabaseClient.instance.auth.signOut() } catch (_: Exception) {}
                                throw eSignUp
                            }
                        } else {
                            throw eSignUp
                        }
                    } else {
                        throw eSignUp
                    }
                }

                // Pastikan sesi Auth aktif sebelum insert/upsert ke public.users (jika RLS aktif)
                if (SupabaseClient.instance.auth.currentSessionOrNull() == null) {
                    try {
                        SupabaseClient.instance.auth.signInWith(Email) {
                            email = emailInput
                            password = passwordInput
                        }
                        if (userId.isNullOrEmpty()) {
                            userId = SupabaseClient.instance.auth.currentUserOrNull()?.id
                        }
                    } catch (eSignIn: Exception) {
                        Log.w("REGISTER_USERS_TABLE", "Sign-in pasca signup dilewati: ${eSignIn.message}")
                    }
                }

                if (userId.isNullOrEmpty()) {
                    val errMsg = "Registrasi gagal: ID user dari Supabase Auth kosong sehingga tidak dapat menyimpan ke tabel public.users."
                    Log.e("REGISTER_USERS_TABLE", errMsg)
                    resetTombolDaftar()
                    tampilkanErrorRegistrasi("Gagal Menyimpan Profil", errMsg)
                    return@launch
                }

                // 2. Simpan / Sinkronkan Data Profil ke Tabel 'users' Supabase
                val syncResult = BakeryStorageManager.sinkronkanUserKeTabelUsers(
                    context = this@RegisterActivity,
                    preferredUsername = usernameInput,
                    preferredNamaLengkap = usernameInput,
                    explicitUserId = userId,
                    explicitEmail = emailInput,
                    explicitPassword = passwordInput
                )

                if (syncResult.isFailure) {
                    val syncErr = syncResult.exceptionOrNull()
                    val rawError = syncErr?.message ?: "Unknown error saat insert/upsert ke public.users"
                    Log.e("REGISTER_USERS_TABLE", "Gagal insert/upsert ke public.users: $rawError", syncErr)
                    resetTombolDaftar()
                    tampilkanErrorRegistrasi(
                        "Gagal Simpan ke Database",
                        "Akun Auth terbuat, tetapi gagal menyimpan profil ke tabel public.users:\n$rawError"
                    )
                    return@launch
                }

                // 3. Simpan data profil ke Preferences lokal untuk sesi login pertama
                getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE).edit()
                    .putString("profile_name", usernameInput)
                    .putString("profile_full_name", usernameInput)
                    .putString("profile_email", emailInput)
                    .putString("current_user_id", userId)
                    .apply()

                // Keluar dari sesi auto-login sementara agar user masuk melalui LoginActivity secara bersih
                try {
                    SupabaseClient.instance.auth.signOut()
                } catch (_: Exception) {}

                Toast.makeText(this@RegisterActivity, "Registrasi berhasil! Silakan masuk.", Toast.LENGTH_SHORT).show()
                finish()
                overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("REGISTER_USERS_TABLE", "Gagal daftar: ${e.message}", e)
                resetTombolDaftar()
                val msg = e.message?.lowercase().orEmpty()
                val pesan = when {
                    msg.contains("already registered") || msg.contains("already exists") ->
                        "Email sudah terdaftar. Silakan masuk atau gunakan Lupa Password."
                    msg.contains("weak") || msg.contains("at least 6") ->
                        "Password terlalu lemah (minimal 6 karakter)."
                    msg.contains("network") || msg.contains("timeout") ->
                        "Koneksi bermasalah. Periksa internet Anda dan coba lagi."
                    else -> "Gagal daftar: ${e.message}"
                }
                Toast.makeText(this@RegisterActivity, pesan, Toast.LENGTH_LONG).show()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        super.onBackPressed()
        overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
    }
}
