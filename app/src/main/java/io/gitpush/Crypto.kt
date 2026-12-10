package io.gitpush

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * GitHub PAT storage: AES-256-GCM, key generated inside the Android Keystore (non-exportable).
 * Only "iv:ciphertext" (Base64) is persisted. The plaintext token is decrypted on demand, never logged.
 */
object TokenStore {
    private const val ALIAS = "gfp_pat_aes256_v1"
    private const val PREFS = "gfp_secure"
    private val AAD = "io.gitpush:github-pat".toByteArray(Charsets.UTF_8)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    fun save(ctx: Context, token: String, p: Profile) {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        c.updateAAD(AAD)
        val iv = c.iv
        val raw = token.toByteArray(Charsets.UTF_8)
        val ct = c.doFinal(raw)
        raw.fill(0)
        val blob = Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("blob", blob)
            .putString("login", p.login)
            .putString("name", p.name)
            .putString("email", p.email)
            .putLong("uid", p.id)
            .commit()
    }

    fun has(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("blob", null) != null

    /** Returns the decrypted token, or null when absent / undecryptable (key invalidated). */
    fun get(ctx: Context): String? {
        val blob = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("blob", null) ?: return null
        return try {
            val parts = blob.split(":")
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ct = Base64.decode(parts[1], Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            c.updateAAD(AAD)
            val pt = c.doFinal(ct)
            val s = String(pt, Charsets.UTF_8)
            pt.fill(0)
            s
        } catch (e: Exception) {
            clear(ctx)
            null
        }
    }

    fun profile(ctx: Context): Profile? {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val login = sp.getString("login", null) ?: return null
        return Profile(login, sp.getLong("uid", 0), sp.getString("name", login) ?: login, sp.getString("email", "") ?: "")
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        try {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)
        } catch (_: Exception) {
        }
    }
}
