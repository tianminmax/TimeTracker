package app.timetracker.plugins.webdav

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalSettingsTest {
    @Test
    fun encryptsCredentialsAndPersistsDeviceIdentity() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val settings = LocalSettings(context)
        val account = UUID.randomUUID().toString()
        val password = UUID.randomUUID().toString()
        settings.save(DavSettings("https://example.test/", "usage", account, password))
        val reloaded = LocalSettings(context)
        val saved = requireNotNull(reloaded.load())
        assertTrue(saved.username == account && saved.password == password)
        val raw = File(context.noBackupFilesDir, "webdav-sync/settings").readBytes().decodeToString()
        assertFalse(account in raw || password in raw)

        val id = settings.deviceId()
        val replacement = UUID.randomUUID().toString()
        reloaded.save(DavSettings(saved.address, saved.directory, saved.username, replacement))
        assertTrue(LocalSettings(context).load()?.password == replacement)
        assertEquals(id, LocalSettings(context).deviceId())
    }
}
