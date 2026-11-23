package dev.emil.hikari.core.data.platform

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * AES-256-GCM with a key that lives in the Android Keystore and never leaves it.
 * Ciphertext is stored in `noBackupFilesDir`, so it is excluded from cloud/device backups.
 * If the key becomes unusable (e.g. after a restore to another device) the entry is
 * dropped and the user simply signs in again.
 */
class KeystoreSecretStore(context: Context) : SecretStore {
    private val dir = File(context.noBackupFilesDir, "secrets")
    private val mutex = Mutex()

    override suspend fun read(name: String): ByteArray? = io {
        val file = fileFor(name)
        if (!file.exists()) return@io null
        runCatching {
            val bytes = file.readBytes()
            val ivLength = bytes[0].toInt()
            val iv = bytes.copyOfRange(1, 1 + ivLength)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            cipher.doFinal(bytes, 1 + ivLength, bytes.size - 1 - ivLength)
        }.getOrElse {
            file.delete()
            null
        }
    }

    override suspend fun write(name: String, value: ByteArray) = io {
        dir.mkdirs()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val iv = cipher.iv
        val out = byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(value)
        val tmp = File(dir, "${safe(name)}.tmp")
        tmp.writeBytes(out)
        if (!tmp.renameTo(fileFor(name))) {
            fileFor(name).delete()
            tmp.renameTo(fileFor(name))
        }
        Unit
    }

    override suspend fun delete(name: String) = io { fileFor(name).delete(); Unit }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { mutex.withLock { block() } }

    private fun fileFor(name: String) = File(dir, "${safe(name)}.bin")

    private fun safe(name: String) = name.filter { it.isLetterOrDigit() || it == '_' || it == '-' }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "hikari_session_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
