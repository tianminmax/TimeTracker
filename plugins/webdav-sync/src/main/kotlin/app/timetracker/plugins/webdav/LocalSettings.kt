package app.timetracker.plugins.webdav

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

internal class LocalSettings(context: Context) {
    private val directory = File(context.applicationContext.noBackupFilesDir, "webdav-sync")
    private val configuration = File(directory, "settings")

    fun load(): DavSettings? {
        if (!configuration.exists()) return null
        try {
            val encrypted = configuration.readBytes()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, encrypted.copyOfRange(0, 12)))
            val values = JSONObject(decodeUtf8(cipher.doFinal(encrypted, 12, encrypted.size - 12)))
            return DavSettings(values.getString("address"), values.getString("directory"),
                values.getString("username"), values.getString("password"))
        } catch (_: Exception) {
            throw SyncFailure("Cannot decrypt saved WebDAV settings. Enter them again and save.")
        }
    }

    fun save(settings: DavSettings) {
        settings.collection()
        try {
            val bytes = JSONObject().apply {
                put("address", settings.address)
                put("directory", settings.directory)
                put("username", settings.username)
                put("password", settings.password)
            }.toString().toByteArray(Charsets.UTF_8)
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key(create = true)) }
            atomicWrite(configuration, cipher.iv + cipher.doFinal(bytes))
        } catch (_: Exception) {
            throw SyncFailure("Cannot save encrypted WebDAV settings")
        }
    }

    fun deviceId(): String {
        val file = File(directory, "device-id")
        storedDeviceId()?.let { return it }
        return UUID.randomUUID().toString().also { atomicWrite(file, it.toByteArray(Charsets.UTF_8)) }
    }

    fun storedDeviceId(): String? {
        val file = File(directory, "device-id")
        return if (file.exists()) file.readText().also { check(deviceIdPattern.matches(it)) } else null
    }

    fun cache(settings: DavSettings): SnapshotCache {
        val scope = "${settings.collection()}\n${settings.username}".toByteArray(Charsets.UTF_8)
        val hash = MessageDigest.getInstance("SHA-256").digest(scope).joinToString("") { "%02x".format(it) }
        return SnapshotCache(File(directory, "cache/$hash"))
    }

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
    }

    private companion object {
        const val KEY_ALIAS = "app.timetracker.webdav.settings.v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
