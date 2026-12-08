package com.rusertech.mobile.util

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Cifrado AES-GCM con una clave de Android Keystore (no exportable). Guarda la
 * credencial del teléfono en DataStore sin dejarla en claro.
 *
 * [decrypt] distingue dos fallas:
 *  - permanente (la clave ya no existe o no corresponde: restauración,
 *    bloqueo de pantalla borrado, dato corrupto): hay que activar de nuevo;
 *  - transitoria (Keystore ocupado, típico justo después del arranque en
 *    MIUI/OneUI): se reintenta en el próximo pedido, sin borrar nada.
 */
object SecureStore {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "rusertech_device_token"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    /** Base64 de IV (12 bytes) + texto cifrado con su tag. */
    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val out = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    sealed interface Decrypted {
        data class Ok(val plain: String) : Decrypted
        /** La credencial guardada no se va a poder leer nunca más. */
        data object Permanent : Decrypted
        /** Falla pasajera del Keystore: reintentar más tarde. */
        data object Transient : Decrypted
    }

    fun decrypt(encoded: String): Decrypted {
        val data = try {
            Base64.decode(encoded, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            return Decrypted.Permanent
        }
        if (data.size <= IV_BYTES) return Decrypted.Permanent
        return try {
            val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            // Sin la clave no se genera una nueva: lo cifrado con la anterior se perdió.
            val key = (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
                ?: return Decrypted.Permanent
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, data.copyOfRange(0, IV_BYTES)))
            Decrypted.Ok(String(cipher.doFinal(data, IV_BYTES, data.size - IV_BYTES), Charsets.UTF_8))
        } catch (e: javax.crypto.AEADBadTagException) {
            Decrypted.Permanent
        } catch (e: android.security.keystore.KeyPermanentlyInvalidatedException) {
            Decrypted.Permanent
        } catch (e: java.security.UnrecoverableKeyException) {
            Decrypted.Permanent
        } catch (e: Exception) {
            Decrypted.Transient
        }
    }
}
