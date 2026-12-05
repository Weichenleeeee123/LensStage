package com.lensstage.app.state

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Stores the long-lived gateway key outside the APK and binds it to its HTTPS address. */
internal object ProxyCredentialStore {
    private const val ALIAS = "lensstage-vertex-proxy"
    private const val PROVIDER = "AndroidKeyStore"
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12

    @Synchronized
    fun seal(base: String, token: String): String {
        val store = keyStore()
        val key = key(store) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(base.trimEnd('/').toByteArray(Charsets.UTF_8))
        check(cipher.iv.size == IV_BYTES)
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(token.toByteArray(Charsets.UTF_8)))
    }

    fun open(base: String, sealed: String): String {
        val bytes = Base64.getDecoder().decode(sealed)
        require(bytes.size > IV_BYTES)
        val key = checkNotNull(key(keyStore()))
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV_BYTES))
        cipher.updateAAD(base.trimEnd('/').toByteArray(Charsets.UTF_8))
        return cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).toString(Charsets.UTF_8)
    }

    private fun keyStore() = KeyStore.getInstance(PROVIDER).apply { load(null) }
    private fun key(store: KeyStore) = store.getKey(ALIAS, null) as? SecretKey
}
