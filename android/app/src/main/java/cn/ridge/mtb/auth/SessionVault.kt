package cn.ridge.mtb

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import java.time.Instant
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class SessionVault(private val context: Context) : AccountVault {
    private val file by lazy { AtomicFile(File(context.noBackupFilesDir, "ridge-account-v1")) }
    private val alias = "cn.ridge.mtb.session.v1"
    private val algorithm = "AES/GCM/NoPadding"

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    override fun read(): LoginSession? {
        val data = try {
            file.readFully()
        } catch (_: java.io.FileNotFoundException) {
            return null
        }
        return try {
            require(data.size in 29..1024)
            val cipher = Cipher.getInstance(algorithm)
            cipher.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, data, 0, 12))
            val raw = cipher.doFinal(data, 12, data.size - 12)
            try {
                DataInputStream(raw.inputStream()).use { input ->
                    val profile = Account(UUID.fromString(input.readUTF()), input.readUTF(),
                        Instant.ofEpochMilli(input.readLong()))
                    LoginSession(profile, input.readUTF(), input.readBoolean())
                }
            } finally { raw.fill(0) }
        } catch (_: javax.crypto.AEADBadTagException) {
            // The Android keystore changed or the local file is no longer authentic.
            clear()
            null
        }
    }

    override fun write(session: LoginSession) {
        if (session.pendingLogout || read()?.account?.id != session.account.id) RideSync.stop(context)
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use {
            it.writeUTF(session.account.id.toString())
            it.writeUTF(session.account.lastFour)
            it.writeLong(session.account.expiresAt.toEpochMilli())
            it.writeUTF(session.token)
            it.writeBoolean(session.pendingLogout)
        }
        val cipher = Cipher.getInstance(algorithm)
        cipher.init(Cipher.ENCRYPT_MODE, secret())
        val raw = buffer.toByteArray()
        val encrypted = try { cipher.doFinal(raw) } finally { raw.fill(0) }
        check(cipher.iv.size == 12)
        val stream = file.startWrite()
        try {
            stream.write(cipher.iv)
            stream.write(encrypted)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    override fun clear() { file.delete(); RideSync.stop(context) }
}
