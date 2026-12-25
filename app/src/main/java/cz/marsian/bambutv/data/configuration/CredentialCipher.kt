package cz.marsian.bambutv.data.configuration

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class CredentialUnavailable : GeneralSecurityException()

internal class CredentialCipher(
    private val key: (encrypting: Boolean) -> SecretKey,
    private val replaceInvalidatedKey: (() -> SecretKey)? = null,
) {
    fun encrypt(configuration: PrinterConfiguration): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        try {
            cipher.init(Cipher.ENCRYPT_MODE, key(true))
        } catch (error: KeyPermanentlyInvalidatedException) {
            val replacement = replaceInvalidatedKey ?: throw error
            cipher.init(Cipher.ENCRYPT_MODE, replacement())
        }
        check(cipher.iv.size == IV_BYTES)
        cipher.updateAAD(associatedData(configuration.host, configuration.serial))
        val plaintext = configuration.accessCode.encodeToByteArray()
        return try {
            Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(plaintext))
        } finally {
            plaintext.fill(0)
        }
    }

    fun decrypt(host: String, serial: String, encrypted: String): String {
        val bytes = Base64.getDecoder().decode(encrypted)
        require(bytes.size > IV_BYTES + TAG_BITS / 8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
        cipher.updateAAD(associatedData(host, serial))
        val plaintext = cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES)
        return try {
            plaintext.decodeToString(throwOnInvalidSequence = true)
        } finally {
            plaintext.fill(0)
        }
    }

    private fun associatedData(host: String, serial: String) =
        "BambuTV printer configuration v1\u0000$host\u0000$serial".encodeToByteArray()

    private companion object {
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}

internal class AndroidCredentialKeys(private val alias: String = "bambutv-printer-access-v1") {

    fun cipher() = CredentialCipher(::loadOrCreate, ::replaceInvalidated)

    @Synchronized
    private fun loadOrCreate(encrypting: Boolean): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        return store.getKey(alias, null) as? SecretKey
            ?: if (encrypting) generate() else throw CredentialUnavailable()
    }

    @Synchronized
    private fun replaceInvalidated(): SecretKey {
        KeyStore.getInstance(PROVIDER).apply {
            load(null)
            deleteEntry(alias)
        }
        return generate()
    }

    private fun generate(): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            generateKey()
        }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
    }
}
