package com.mt.internetbridge.security

import android.util.Base64
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Password-encrypted invitation envelope. Never put the password in the shared link. */
object InvitationCrypto {
    private const val PREFIX = "mtbridge://join/"
    private const val ITERATIONS = 210000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12

    fun encrypt(invitation: String, password: CharArray): String {
        require(password.isNotEmpty()) { "Set a link password before sharing." }
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val key = derive(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(invitation.toByteArray(Charsets.UTF_8))
        return PREFIX + Base64.encodeToString(salt + iv + encrypted, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    fun decrypt(link: String, password: CharArray): String {
        require(link.startsWith(PREFIX)) { "This is not a password-protected MT Bridge link." }
        require(password.isNotEmpty()) { "Enter the Sender's link password." }
        val payload = Base64.decode(link.removePrefix(PREFIX), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        require(payload.size > SALT_BYTES + IV_BYTES + 16) { "Invitation link is incomplete." }
        val salt = payload.copyOfRange(0, SALT_BYTES)
        val iv = payload.copyOfRange(SALT_BYTES, SALT_BYTES + IV_BYTES)
        val ciphertext = payload.copyOfRange(SALT_BYTES + IV_BYTES, payload.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, derive(password, salt), GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext).toString(Charsets.UTF_8).also {
            require(it.startsWith("meshrabiya://")) { "Decrypted invitation is invalid." }
        }
    }

    private fun derive(password: CharArray, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, ITERATIONS, 256)
        return try {
            SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally { spec.clearPassword() }
    }
}
