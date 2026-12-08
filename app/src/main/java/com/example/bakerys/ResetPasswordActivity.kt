package com.example.bakerys

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.util.Patterns
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.bakerys.databinding.ActivityResetPasswordBinding
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.handleDeeplinks
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Columns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.MessageDigest

@kotlinx.serialization.InternalSerializationApi
class ResetPasswordActivity : AppCompatActivity() {

    private lateinit var binding: ActivityResetPasswordBinding
    private var isRecoveryMode = false
    private var passwordBaruContainer: View? = null
    private var konfirmasiPasswordContainer: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityResetPasswordBinding.inflate(layoutInflater)
        setContentView(binding.root)

        inisialisasiTampilanMode()
        tanganiDeepLink(intent)
        if (!isRecoveryMode) {
            isiEmailDariIntent(intent)
        }

        binding.btnSimpanPassword.setOnClickListener {
            if (!binding.btnSimpanPassword.isEnabled) return@setOnClickListener
            prosesResetPassword()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        tanganiDeepLink(intent)
    }

    private fun inisialisasiTampilanMode() {
        val otpContainer = binding.etOtp1.parent as? View
        val cardContent = otpContainer?.parent as? ViewGroup
        val otpIndex = cardContent?.indexOfChild(otpContainer) ?: -1

        // Sembunyikan permanen label & 6 kotak Kode OTP (murni pakai link email)
        otpContainer?.visibility = View.GONE
        if (otpIndex > 0) {
            cardContent?.getChildAt(otpIndex - 1)?.visibility = View.GONE
        }

        passwordBaruContainer = binding.etPasswordBaru.parent as? View
        konfirmasiPasswordContainer = binding.etKonfirmasiPassword.parent as? View

        terapkanModeTampilan(recovery = false)
    }

    private fun terapkanModeTampilan(recovery: Boolean) {
        isRecoveryMode = recovery
        val visibilityPassword = if (recovery) View.VISIBLE else View.GONE
        passwordBaruContainer?.visibility = visibilityPassword
        konfirmasiPasswordContainer?.visibility = visibilityPassword
        binding.btnSimpanPassword.text = if (recovery) {
            "Simpan Password Baru"
        } else {
            "Kirim Link Reset Password"
        }
    }

    private fun tanganiDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "bakerys" || data.host != "reset-password") return

        terapkanModeTampilan(recovery = true)

        val authEmail = try {
            SupabaseClient.instance.auth.currentUserOrNull()?.email
        } catch (_: Exception) {
            null
        }
        if (!authEmail.isNullOrBlank() && binding.etResetEmail.text.isNullOrBlank()) {
            binding.etResetEmail.setText(authEmail)
        }

        try {
            SupabaseClient.instance.handleDeeplinks(intent) { session ->
                runOnUiThread {
                    terapkanModeTampilan(recovery = true)
                    val sessionEmail = session.user?.email
                        ?: try {
                            SupabaseClient.instance.auth.currentUserOrNull()?.email
                        } catch (_: Exception) {
                            null
                        }
                    if (!sessionEmail.isNullOrBlank() && binding.etResetEmail.text.isNullOrBlank()) {
                        binding.etResetEmail.setText(sessionEmail)
                    }
                    Toast.makeText(
                        this,
                        "Tautan reset terverifikasi! Silakan masukkan password baru Anda.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        } catch (e: Exception) {
            Log.e("RESET_PASSWORD", "Gagal memproses deep link recovery: ${e.message}", e)
            tampilkanError("Tautan reset password tidak valid atau sudah kedaluwarsa. Silakan kirim ulang link reset.")
        }
    }

    private fun isiEmailDariIntent(intent: Intent?) {
        val raw = intent?.getStringExtra("EXTRA_EMAIL_OR_USERNAME")?.trim().orEmpty()
        if (raw.isEmpty()) return

        if (raw.contains("@")) {
            binding.etResetEmail.setText(raw)
        } else {
            lifecycleScope.launch {
                try {
                    val result = SupabaseClient.instance.from("users")
                        .select(Columns.list("email")) {
                            filter { eq("username", raw) }
                            limit(1)
                        }.decodeList<JsonObject>()
                    val emailDb = result.firstOrNull()?.get("email")?.jsonPrimitive?.contentOrNull
                        ?.takeIf { it.isNotBlank() && it != "null" }
                    if (!emailDb.isNullOrBlank() && binding.etResetEmail.text.isNullOrBlank()) {
                        binding.etResetEmail.setText(emailDb)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun prosesResetPassword() {
        val isPasswordVisible = passwordBaruContainer?.visibility == View.VISIBLE

        if (isRecoveryMode || isPasswordVisible) {
            val passwordBaru = binding.etPasswordBaru.text.toString().trim()
            val konfirmasiPassword = binding.etKonfirmasiPassword.text.toString().trim()

            if (passwordBaru.isEmpty() || konfirmasiPassword.isEmpty()) {
                Toast.makeText(this, "Password baru dan konfirmasi password wajib diisi.", Toast.LENGTH_SHORT).show()
                binding.etPasswordBaru.requestFocus()
                return
            }
            if (passwordBaru.length < 6) {
                binding.etPasswordBaru.error = "Minimal 6 karakter"
                binding.etPasswordBaru.requestFocus()
                Toast.makeText(this, "Password baru minimal 6 karakter.", Toast.LENGTH_SHORT).show()
                return
            }
            if (passwordBaru != konfirmasiPassword) {
                binding.etKonfirmasiPassword.error = "Tidak cocok"
                binding.etKonfirmasiPassword.requestFocus()
                Toast.makeText(this, "Konfirmasi password tidak cocok.", Toast.LENGTH_SHORT).show()
                return
            }

            simpanPasswordBaruKeSupabase(passwordBaru)
            return
        }

        val inputEmailAtauUsername = binding.etResetEmail.text.toString().trim()
        if (inputEmailAtauUsername.isEmpty()) {
            binding.etResetEmail.error = "Email wajib diisi"
            binding.etResetEmail.requestFocus()
            Toast.makeText(this, "Email harus diisi terlebih dahulu.", Toast.LENGTH_SHORT).show()
            return
        }

        kirimEmailResetPassword(inputEmailAtauUsername)
    }

    private suspend fun selesaikanEmailDariInput(input: String): String? {
        if (input.contains("@")) {
            return if (Patterns.EMAIL_ADDRESS.matcher(input).matches()) input else null
        }
        return try {
            val rows = SupabaseClient.instance.from("users")
                .select(Columns.list("email")) {
                    filter { eq("username", input) }
                    limit(1)
                }.decodeList<JsonObject>()
            rows.firstOrNull()?.get("email")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() && it != "null" && Patterns.EMAIL_ADDRESS.matcher(it).matches() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun kirimEmailResetPassword(inputEmailAtauUsername: String) {
        binding.btnSimpanPassword.isEnabled = false
        binding.btnSimpanPassword.text = "Mengirim link..."

        lifecycleScope.launch {
            try {
                val targetEmail = selesaikanEmailDariInput(inputEmailAtauUsername)
                if (targetEmail == null) {
                    val pesan = if (inputEmailAtauUsername.contains("@")) {
                        "Format email tidak valid."
                    } else {
                        "Username \"$inputEmailAtauUsername\" tidak ditemukan. Masukkan alamat email akun Anda."
                    }
                    tampilkanError(pesan)
                    return@launch
                }

                if (binding.etResetEmail.text.toString().trim() != targetEmail) {
                    binding.etResetEmail.setText(targetEmail)
                }

                SupabaseClient.instance.auth.resetPasswordForEmail(
                    email = targetEmail,
                    redirectUrl = "bakerys://reset-password"
                )
                Toast.makeText(
                    this@ResetPasswordActivity,
                    "Link reset password telah dikirim ke $targetEmail. Cek kotak masuk atau folder Spam.",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("RESET_PASSWORD", "Gagal kirim email reset: ${e.message}", e)
                tampilkanError(terjemahkanErrorAuth(e, "Gagal mengirim link reset password"))
            } finally {
                binding.btnSimpanPassword.isEnabled = true
                terapkanModeTampilan(recovery = isRecoveryMode)
            }
        }
    }

    private fun hashPasswordDb(plainPassword: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(plainPassword.toByteArray(Charsets.UTF_8))
        return "auth_" + digest.joinToString("") { "%02x".format(it) }.take(48)
    }

    private fun simpanPasswordBaruKeSupabase(passwordBaru: String) {
        binding.btnSimpanPassword.isEnabled = false
        binding.btnSimpanPassword.text = "Menyimpan password..."

        lifecycleScope.launch {
            try {
                SupabaseClient.instance.auth.updateUser {
                    password = passwordBaru
                }

                val currentUser = try {
                    SupabaseClient.instance.auth.currentUserOrNull()
                } catch (_: Exception) {
                    null
                }
                val userEmail = currentUser?.email?.takeIf { it.isNotBlank() }
                    ?: binding.etResetEmail.text.toString().trim().takeIf { it.contains("@") }
                val userId = currentUser?.id?.takeIf { it.isNotBlank() }

                val hashedPassword = hashPasswordDb(passwordBaru)
                try {
                    if (!userEmail.isNullOrBlank()) {
                        SupabaseClient.instance.from("users").update(
                            buildJsonObject {
                                put("password", hashedPassword)
                            }
                        ) {
                            filter { eq("email", userEmail) }
                        }
                    } else if (!userId.isNullOrBlank()) {
                        SupabaseClient.instance.from("users").update(
                            buildJsonObject {
                                put("password", hashedPassword)
                            }
                        ) {
                            filter { eq("id", userId) }
                        }
                    }
                } catch (eDb: CancellationException) {
                    throw eDb
                } catch (eDb: Exception) {
                    Log.w("RESET_PASSWORD", "Gagal update kolom password di public.users: ${eDb.message}")
                }

                try {
                    SupabaseClient.instance.auth.signOut()
                } catch (_: Exception) {
                }
                BakeryStorageManager.bersihkanCacheSesiLokal(this@ResetPasswordActivity)

                Toast.makeText(
                    this@ResetPasswordActivity,
                    "Password berhasil diubah! Silakan login kembali.",
                    Toast.LENGTH_LONG
                ).show()

                val loginIntent = Intent(this@ResetPasswordActivity, LoginActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
                }
                startActivity(loginIntent)
                overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("RESET_PASSWORD", "Gagal ubah password: ${e.message}", e)
                tampilkanError(terjemahkanErrorAuth(e, "Gagal mengubah password"))
            } finally {
                binding.btnSimpanPassword.isEnabled = true
                terapkanModeTampilan(recovery = isRecoveryMode)
            }
        }
    }

    private fun terjemahkanErrorAuth(e: Exception, prefix: String): String {
        val msg = e.message?.lowercase().orEmpty()
        return when {
            msg.contains("rate limit") || msg.contains("429") || msg.contains("security purposes") ||
                msg.contains("over_email_send_rate_limit") || msg.contains("too many requests") ->
                "Terlalu sering meminta reset password. Tunggu sekitar 60 detik lalu coba lagi."
            msg.contains("same_password") || msg.contains("different from the old") ->
                "Password baru tidak boleh sama dengan password lama Anda."
            msg.contains("weak") || msg.contains("at least 6") ->
                "Password terlalu lemah (minimal 6 karakter)."
            msg.contains("user not found") || msg.contains("invalid login") || msg.contains("email not found") ->
                "Akun dengan email tersebut tidak ditemukan."
            msg.contains("session") && (msg.contains("missing") || msg.contains("not found") || msg.contains("expired")) ->
                "Sesi reset password tidak ditemukan atau sudah kedaluwarsa. Buka kembali link terbaru dari email Anda."
            msg.contains("network") || msg.contains("timeout") || msg.contains("unable to resolve host") ->
                "Koneksi internet bermasalah atau timeout. Periksa jaringan Anda."
            else -> "$prefix: ${e.message ?: "Terjadi kesalahan pada server"}"
        }
    }

    private fun tampilkanError(pesan: String) {
        Toast.makeText(this, pesan, Toast.LENGTH_LONG).show()
        if (!isFinishing && !isDestroyed) {
            AlertDialog.Builder(this)
                .setTitle("Reset Password Gagal")
                .setMessage(pesan)
                .setPositiveButton("OK", null)
                .show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        super.onBackPressed()
        overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
    }
}
