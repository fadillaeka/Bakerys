package com.example.bakerys

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

@kotlinx.serialization.InternalSerializationApi
class LoginActivity : AppCompatActivity() {

    private lateinit var etLoginUsername: EditText
    private lateinit var etLoginPassword: EditText
    private lateinit var btnMasukLogin: MaterialButton
    private lateinit var tvLupaPassword: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)

        etLoginUsername = findViewById(R.id.etLoginUsername)
        etLoginPassword = findViewById(R.id.etLoginPassword)
        btnMasukLogin = findViewById(R.id.btnMasukLogin)
        tvLupaPassword = findViewById(R.id.tvLupaPassword)

        tvLupaPassword.setOnClickListener {
            val intent = Intent(this, ResetPasswordActivity::class.java).apply {
                val input = etLoginUsername.text.toString().trim()
                if (input.isNotEmpty()) {
                    putExtra("EXTRA_EMAIL_OR_USERNAME", input)
                }
            }
            startActivity(intent)
        }

        btnMasukLogin.setOnClickListener {
            if (!btnMasukLogin.isEnabled) return@setOnClickListener

            val username = etLoginUsername.text.toString().trim()
            val password = etLoginPassword.text.toString().trim()

            if (username.isNotEmpty() && password.isNotEmpty()) {
                btnMasukLogin.isEnabled = false
                btnMasukLogin.text = "Memproses..."
                loginDenganUsername(username, password)
            } else {
                Toast.makeText(this, "Masukkan username dan password!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun resetTombolMasuk() {
        btnMasukLogin.isEnabled = true
        btnMasukLogin.text = "Masuk"
    }

    private fun loginDenganUsername(usernameInput: String, passwordInput: String) {
        lifecycleScope.launch {
            try {
                var userEmail = ""

                if (usernameInput.contains("@")) {
                    // Jika pengguna mengetik email langsung
                    userEmail = usernameInput
                } else {
                    // Cari email di tabel 'users' berdasarkan username (case-insensitive via ilike, fallback eq)
                    try {
                        val result = SupabaseClient.instance.from("users")
                            .select(Columns.list("email")) {
                                filter {
                                    ilike("username", usernameInput)
                                }
                                limit(1)
                            }.decodeList<JsonObject>()

                        if (result.isNotEmpty()) {
                            userEmail = result.first()["email"]?.jsonPrimitive?.contentOrNull?.takeIf { it != "null" } ?: ""
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (eUsers: Exception) {
                        android.util.Log.e("LOGIN_USERS_QUERY", "Catatan query users: ${eUsers.message}")
                    }

                    // Cek juga di SharedPreferences jika tersimpan lokal
                    if (userEmail.isEmpty()) {
                        val savedName = getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE).getString("profile_name", null)
                        val savedEmail = getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE).getString("profile_email", null)
                        if (savedName.equals(usernameInput, ignoreCase = true) && !savedEmail.isNullOrEmpty()) {
                            userEmail = savedEmail
                        }
                    }
                }

                if (userEmail.isEmpty()) {
                    Toast.makeText(this@LoginActivity, "Username/Email tidak ditemukan! Coba masuk menggunakan email terdaftar.", Toast.LENGTH_LONG).show()
                    resetTombolMasuk()
                    return@launch
                }

                // 2. Login ke Supabase Auth menggunakan email dan password
                SupabaseClient.instance.auth.signInWith(Email) {
                    email = userEmail
                    password = passwordInput
                }

                // Bersihkan cache sesi akun sebelumnya agar data akun lama tidak tertinggal
                BakeryStorageManager.bersihkanCacheSesiLokal(this@LoginActivity)

                // Sinkronkan / buat baris di tabel `users` bila user baru mendaftar dan belum punya profil di DB
                val preferredName = if (!usernameInput.contains("@")) usernameInput else null
                val syncResult = BakeryStorageManager.sinkronkanUserKeTabelUsers(
                    context = this@LoginActivity,
                    preferredUsername = preferredName,
                    preferredNamaLengkap = preferredName,
                    explicitEmail = userEmail,
                    explicitPassword = passwordInput
                )
                if (syncResult.isFailure) {
                    val syncErr = syncResult.exceptionOrNull()
                    android.util.Log.e(
                        "LOGIN_USER_SYNC",
                        "Gagal sinkronisasi user ke tabel users: ${syncErr?.message}",
                        syncErr
                    )
                }

                val authUser = SupabaseClient.instance.auth.currentUserOrNull()
                val authUserId = authUser?.id
                val metaUsername = authUser?.userMetadata?.get("username")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() && it != "null" }
                val metaNamaLengkap = authUser?.userMetadata?.get("nama_lengkap")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() && it != "null" }

                var userRole = "user"
                var dbUsername = ""
                var dbNamaLengkap = ""
                var dbBio = ""
                var dbFoto = ""
                var dbSatuan = ""

                // Periksa profil & status blokir user dari tabel 'users'
                try {
                    val userCheck = SupabaseClient.instance.from("users")
                        .select(Columns.list("role", "username", "nama_lengkap", "bio", "foto_profil", "satuan_pengukuran")) {
                            filter {
                                if (!authUserId.isNullOrEmpty()) {
                                    eq("id", authUserId)
                                } else {
                                    eq("email", userEmail)
                                }
                            }
                            limit(1)
                        }.decodeList<JsonObject>()

                    val userObj = userCheck.firstOrNull()
                    userRole = userObj?.get("role")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" } ?: "user"
                    dbUsername = userObj?.get("username")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" } ?: ""
                    dbNamaLengkap = userObj?.get("nama_lengkap")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" } ?: ""
                    dbBio = userObj?.get("bio")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" } ?: ""
                    dbFoto = userObj?.get("foto_profil")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" } ?: ""
                    dbSatuan = userObj?.get("satuan_pengukuran")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" } ?: ""

                    if (userRole.equals("blocked", ignoreCase = true) || userRole.equals("nonaktif", ignoreCase = true)) {
                        SupabaseClient.instance.auth.signOut()
                        BakeryStorageManager.bersihkanCacheSesiLokal(this@LoginActivity)
                        Toast.makeText(this@LoginActivity, "Akun Anda telah dinonaktifkan / diblokir oleh Moderator.", Toast.LENGTH_LONG).show()
                        resetTombolMasuk()
                        return@launch
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (eCheck: Exception) {
                    android.util.Log.e("LOGIN_BLOCK_CHECK", "Gagal cek status role: ${eCheck.message}")
                }

                // Tentukan hak akses admin
                val isAdmin = userRole.equals("admin", ignoreCase = true) ||
                              dbUsername.equals("belanjasapi", ignoreCase = true) ||
                              dbUsername.equals("wapa", ignoreCase = true) ||
                              usernameInput.equals("belanjasapi", ignoreCase = true) ||
                              usernameInput.equals("wapa", ignoreCase = true)

                val resolvedUsername = dbUsername.ifEmpty {
                    metaUsername ?: if (!usernameInput.contains("@")) usernameInput else userEmail.substringBefore("@")
                }
                val resolvedNamaLengkap = dbNamaLengkap.ifEmpty {
                    metaNamaLengkap ?: resolvedUsername
                }

                // Simpan profil akurat ke SharedPreferences
                val sharedPref = getSharedPreferences("BakerysPrefs", Context.MODE_PRIVATE)
                val editor = sharedPref.edit()
                    .putBoolean("is_admin", isAdmin)
                    .putString("profile_role", userRole)
                    .putString("profile_name", resolvedUsername)
                    .putString("profile_full_name", resolvedNamaLengkap)
                    .putString("profile_email", userEmail)
                if (dbBio.isNotEmpty()) {
                    editor.putString("profile_bio", dbBio)
                }
                if (dbFoto.isNotEmpty()) {
                    editor.putString("profile_image_uri", dbFoto)
                }
                if (dbSatuan.isNotEmpty()) {
                    editor.putString("unit_preference", dbSatuan)
                }
                if (!authUserId.isNullOrEmpty()) {
                    editor.putString("current_user_id", authUserId)
                }
                editor.apply()

                Toast.makeText(this@LoginActivity, "Login berhasil!", Toast.LENGTH_SHORT).show()

                // 3. Tutup layar Login dengan kue penuh, lalu pindah ke Beranda tanpa kedipan
                val pastryCover = findViewById<PastryTransitionView>(R.id.pastryTransitionLogin)
                if (pastryCover != null) {
                    pastryCover.animateCover {
                        val intent = Intent(this@LoginActivity, MainActivity::class.java).apply {
                            putExtra("FROM_LOGIN", true)
                        }
                        startActivity(intent)
                        @Suppress("DEPRECATION")
                        overridePendingTransition(0, 0)
                        finish()
                    }
                } else {
                    val intent = Intent(this@LoginActivity, MainActivity::class.java).apply {
                        putExtra("FROM_LOGIN", true)
                    }
                    startActivity(intent)
                    finish()
                }

            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                resetTombolMasuk()
                val msg = e.message?.lowercase().orEmpty()
                val pesan = when {
                    msg.contains("invalid login credentials") || msg.contains("invalid_credentials") ->
                        "Email/username atau password salah."
                    msg.contains("email not confirmed") ->
                        "Email belum diverifikasi. Periksa kotak masuk Anda."
                    msg.contains("network") || msg.contains("timeout") ->
                        "Gagal terhubung ke server. Periksa koneksi internet Anda."
                    else -> "Login gagal: ${e.message}"
                }
                Toast.makeText(this@LoginActivity, pesan, Toast.LENGTH_LONG).show()
            }
        }
    }
}
