package ru.oprawa.kinozal

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Never propagate a provider exception, a file path or caller-supplied data to diagnostics.
private inline fun <T> vaultOperation(block: () -> T): T = try {
    block()
} catch (_: Exception) {
    throw IOException("Не удалось получить доступ к сеансу")
}

// Only JCE is used here so the exact on-disk format can be exercised on the JVM.
internal object SessionRecord {
    private const val MAX_TOKEN = 16 * 1024
    private const val IV = 12
    private const val TAG = 16
    private val header = byteArrayOf(0x4b, 0x5a, 0x01)
    private val prefix = header.size + IV
    private val sizes = (prefix + TAG + 1)..(prefix + TAG + MAX_TOKEN)

    private fun validate(token: String) {
        require(token.length in 1..MAX_TOKEN && token.isNotBlank() && token.none { it.isISOControl() })
    }

    fun seal(token: String, key: SecretKey): ByteArray {
        validate(token)
        val plain = token.encodeToByteArray(throwOnInvalidSequence = true)
        try {
            require(plain.size <= MAX_TOKEN)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            // AndroidKeyStore must generate a fresh random IV on every encryption.
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            check(iv.size == IV)
            cipher.updateAAD(header)
            val encrypted = cipher.doFinal(plain)
            check(encrypted.size == plain.size + TAG)
            return header + iv + encrypted
        } finally {
            plain.fill(0)
        }
    }

    fun open(record: ByteArray, key: SecretKey): String = vaultOperation {
        require(record.size in sizes && header.indices.all { header[it] == record[it] })
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG * 8, record, header.size, IV))
        cipher.updateAAD(header)
        val plain = cipher.doFinal(record, prefix, record.size - prefix)
        try {
            plain.decodeToString(throwOnInvalidSequence = true).also(::validate)
        } finally {
            plain.fill(0)
        }
    }

    fun read(input: DataInputStream, length: Long): ByteArray {
        require(length in sizes.first.toLong()..sizes.last.toLong())
        return ByteArray(length.toInt()).also {
            input.readFully(it)
            check(input.read() == -1)
        }
    }
}

internal class SessionVault(context: Context) {
    private val base = File(requireNotNull(context.noBackupFilesDir), "session.bin")
    private val atomic = AtomicFile(base)
    // Older Android versions keep the committed version in .bak during replacement.
    private val backup = File(base.path + ".bak")

    // A non-blocking presence hint only. Authentication is always checked on read().
    fun hasSession(): Boolean = base.isFile || backup.isFile

    fun read(): String? = synchronized(lock) {
        vaultOperation {
            if (!hasSession()) return@vaultOperation null
            val record = readRecord()
            val key = keyStore().getKey(ALIAS, null) as SecretKey
            SessionRecord.open(record, key)
        }
    }

    fun store(refresh: String) = synchronized(lock) {
        vaultOperation {
            val store = keyStore()
            val record = try {
                val key = store.getKey(ALIAS, null) as? SecretKey ?: generateKey()
                SessionRecord.seal(refresh, key)
            } catch (e: java.security.GeneralSecurityException) {
                // A failed read never resets the key. Only a new sign-in can replace it.
                if (e !is KeyPermanentlyInvalidatedException && e !is UnrecoverableKeyException) throw e
                store.deleteEntry(ALIAS)
                SessionRecord.seal(refresh, generateKey())
            }
            val stream = atomic.startWrite()
            try {
                stream.write(record)
                stream.fd.sync()
                atomic.finishWrite(stream)
            } catch (failure: Throwable) {
                atomic.failWrite(stream)
                throw failure
            }
            // Some Android releases report a failed rename only to the system log.
            check(readRecord().contentEquals(record))
        }
    }

    fun clear() = synchronized(lock) {
        vaultOperation {
            try {
                atomic.delete()
                check(!hasSession())
            } finally {
                keyStore().deleteEntry(ALIAS)
            }
        }
    }

    private fun readRecord() = atomic.openRead().use {
        SessionRecord.read(DataInputStream(it), it.channel.size())
    }

    private fun keyStore() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun generateKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        generator.init(KeyGenParameterSpec.Builder(ALIAS, purposes)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "ru.oprawa.kinozal.session.v1"
        val lock = Any()
    }
}
