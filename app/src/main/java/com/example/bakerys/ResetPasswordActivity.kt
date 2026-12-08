package com.example.bakerys

import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.util.Patterns
import android.view.KeyEvent
import android.view.Window
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.bakerys.databinding.ActivityResetPasswordBinding
import io.github.jan.supabase.auth.OtpType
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
    private lateinit var otpBoxes: List<EditText>
    private var otpSent = false
    private var hasRecoverySession = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityResetPasswordBinding.inflate(layoutInflater)
        setContentView(binding.root)

        otpBoxes = listOf(
            binding.etOtp1,
            binding.etOtp2,
            binding.etOtp3,
            binding.etOtp4,
            binding.etOtp5,
            binding.etOtp6
        )

        setupOtpInputs()
        tanganiDeepLink(intent)
        isiEmailDariIntent(intent)
        perbaruiTeksTombol()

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

    private fun tanganiDeepLink(intent: Intent?) {
        if (intent?.data == null) return
        try {
            SupabaseClient.instance.handleDeeplinks(intent) { session ->
                runOnUiThread {
                    hasRecoverySession = true
                    otpSent = true
                    val sessionEmail = session.user?.email
                    if (!sessionEmail.isNullOrBlank() && binding.etResetEmail.text.isNullOrBlank()) {
                        binding.etResetEmail.setText(sessionEmail)
                    }
                    perbaruiTeksTombol()
                    Toast.makeText(
                        this,
                        "Verifikasi link pemulihan berhasil! Silakan masukkan password baru Anda.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        } catch (e: Exception) {
            Log.e("RESET_PASSWORD", "Gagal memproses deep link recovery: ${e.message}")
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
                } catch (_: Exception) {}
            }
        }
    }

    private fun setupOtpInputs() {
        for (i in otpBoxes.indices) {
            val box = otpBoxes[i]
            box.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val text = s?.toString().orEmpty()
                    if (text.length > 1) {
                        val digits = text.filter { it.isDigit() }
                        if (digits.length >= 6) {
                            for (idx in otpBoxes.indices) {
                                otpBoxes[idx].setText(digits[idx].toString())
                            }
                            otpBoxes.last().setSelection(1)
                        } else {
                            box.setText(text.take(1))
                            box.setSelection(1)
                        }
                    } else if (text.length == 1 && i < otpBoxes.lastIndex) {
                        otpBoxes[i + 1].requestFocus()
                    }
                    perbaruiTeksTombol()
                }
            })

            box.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DEL &&
                    event.action == KeyEvent.ACTION_DOWN &&
                    box.text.isNullOrEmpty() &&
                    i > 0
                ) {
                    otpBoxes[i - 1].requestFocus()
                    otpBoxes[i - 1].setText("")
                    true
                } else {
                    false
                }
            }
        }
    }

    private fun ambilOtp(): String = otpBoxes.joinToString("") { it.text.toString().trim() }

    private fun perbaruiTeksTombol() {
        val otp = ambilOtp()
        binding.btnSimpanPassword.text = if (hasRecoverySession || otp.length == 6) {
            "Simpan Password Baru"
        } else if (!otpSent) {
            "Kirim Kode Verifikasi"
        } else {
            "Kirim Ulang / Simpan Password"
        }
    }

    private fun prosesResetPassword() {
        val inputEmailAtauUsername = binding.etResetEmail.text.toString().trim()
        val otp = ambilOtp()
        val passwordBaru = binding.etPasswordBaru.text.toString().trim()
        val konfirmasiPassword = binding.etKonfirmasiPassword.text.toString().trim()

        if (inputEmailAtauUsername.isEmpty()) {
            binding.etResetEmail.error = "Email wajib diisi"
            binding.etResetEmail.requestFocus()
            Toast.makeText(this, "Email harus diisi terlebih dahulu.", Toast.LENGTH_SHORT).show()
            return
        }

        // Langkah 1: Jika belum ada sesi recovery dan kode OTP belum lengkap 6 digit -> kirim email reset / OTP
        if (!hasRecoverySession && otp.length < 6) {
            if (otp.isNotEmpty() && otp.length < 6) {
                Toast.makeText(this, "Kode OTP harus 6 digit lengkap.", Toast.LENGTH_SHORT).show()
                otpBoxes[otp.length.coerceAtMost(5)].requestFocus()
                return
            }
            kirimEmailResetPassword(inputEmailAtauUsername)
            return
        }

        // Langkah 2: Verifikasi OTP (jika belum pakai deep link) + update password baru ke Supabase Auth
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

        simpanPasswordBaruKeSupabase(inputEmailAtauUsername, otp, passwordBaru)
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
        binding.btnSimpanPassword.text = "Mengirim kode..."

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
                otpSent = true
                otpBoxes.first().requestFocus()
                Toast.makeText(
                    this@ResetPasswordActivity,
                    "Permintaan reset dikirim ke $targetEmail. Cek inbox/spam untuk 6 digit kode OTP atau link pemulihan.",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("RESET_PASSWORD", "Gagal kirim email reset: ${e.message}", e)
                tampilkanError(terjemahkanErrorAuth(e, "Gagal mengirim kode verifikasi"))
            } finally {
                binding.btnSimpanPassword.isEnabled = true
                perbaruiTeksTombol()
            }
        }
    }

    private fun hashPasswordDb(plainPassword: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(plainPassword.toByteArray(Charsets.UTF_8))
        return "auth_" + digest.joinToString("") { "%02x".format(it) }.take(48)
    }

    private fun simpanPasswordBaruKeSupabase(
        inputEmailAtauUsername: String,
        otp: String,
        passwordBaru: String
    ) {
        binding.btnSimpanPassword.isEnabled = false
        binding.btnSimpanPassword.text = "Menyimpan password..."

        lifecycleScope.launch {
            try {
                if (!hasRecoverySession) {
                    val targetEmail = selesaikanEmailDariInput(inputEmailAtauUsername)
                        ?: run {
                            tampilkanError("Format email tidak valid atau username tidak ditemukan.")
                            return@launch
                        }
                    SupabaseClient.instance.auth.verifyEmailOtp(
                        type = OtpType.Email.RECOVERY,
                        email = targetEmail,
                        token = otp
                    )
                    hasRecoverySession = true
                }

                SupabaseClient.instance.auth.updateUser {
                    password = passwordBaru
                }

                // Ambil userId & email sebelum signOut agar baris di public.users ikut ter-update
                val currentUser = try {
                    SupabaseClient.instance.auth.currentUserOrNull()
                } catch (_: Exception) {
                    null
                }
                val userId = currentUser?.id
                val userEmail = currentUser?.email

                val hashedPassword = hashPasswordDb(passwordBaru)
                try {
                    if (!userId.isNullOrBlank()) {
                        SupabaseClient.instance.from("users").update(
                            buildJsonObject {
                                put("password", hashedPassword)
                            }
                        ) {
                            filter { eq("id", userId) }
                        }
                        Log.d("RESET_PASSWORD", "Berhasil update password di tabel public.users untuk id=$userId")
                    } else if (!userEmail.isNullOrBlank()) {
                        SupabaseClient.instance.from("users").update(
                            buildJsonObject {
                                put("password", hashedPassword)
                            }
                        ) {
                            filter { eq("email", userEmail) }
                        }
                        Log.d("RESET_PASSWORD", "Berhasil update password di tabel public.users untuk email=$userEmail")
                    }
                } catch (eDb: CancellationException) {
                    throw eDb
                } catch (eDb: Exception) {
                    Log.w("RESET_PASSWORD", "Gagal update kolom password di public.users: ${eDb.message}")
                }

                // Keluar dari sesi recovery & bersihkan cache sesi lokal agar login ulang pakai password baru
                try {
                    SupabaseClient.instance.auth.signOut()
                } catch (_: Exception) {}
                BakeryStorageManager.bersihkanCacheSesiLokal(this@ResetPasswordActivity)

                tampilkanPopupSukses()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("RESET_PASSWORD", "Gagal verifikasi OTP / ubah password: ${e.message}", e)
                tampilkanError(terjemahkanErrorAuth(e, "Gagal mengubah password"))
            } finally {
                binding.btnSimpanPassword.isEnabled = true
                perbaruiTeksTombol()
            }
        }
    }

    private fun terjemahkanErrorAuth(e: Exception, prefix: String): String {
        val msg = e.message?.lowercase().orEmpty()
        return when {
            msg.contains("otp") && (msg.contains("expired") || msg.contains("invalid") || msg.contains("token")) ->
                "Kode OTP salah atau sudah kedaluwarsa. Silakan kirim ulang kode verifikasi."
            msg.contains("rate limit") || msg.contains("429") || msg.contains("security purposes") ->
                "Terlalu sering meminta reset password. Tunggu sekitar 60 detik lalu coba lagi."
            msg.contains("same_password") || msg.contains("different from the old") ->
                "Password baru tidak boleh sama dengan password lama Anda."
            msg.contains("weak") || msg.contains("at least 6") ->
                "Password terlalu lemah (minimal 6 karakter)."
            msg.contains("user not found") || msg.contains("invalid login") ->
                "Akun dengan email tersebut tidak ditemukan."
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

    private fun tampilkanPopupSukses() {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_succes_password)
        dialog.setCancelable(false)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val btnKembali = dialog.findViewById<Button>(R.id.btnKembaliKeLogin)
        btnKembali.setOnClickListener {
            dialog.dismiss()
            val intent = Intent(this, LoginActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(intent)
            overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
            finish()
        }

        dialog.show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        super.onBackPressed()
        overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
    }
}