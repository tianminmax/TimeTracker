package net.activitywatch.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SanitizedHostnameMigrationTest {
    @Test
    fun legacyHostnames_includesUnsanitizedDeviceNameAndModel() {
        assertEquals(
            listOf("POCO F8 Ultra", "Poco F8 Ultra", "Unknown", "unknown"),
            SanitizedHostnameMigration.legacyHostnames(
                current = "poco_f8_ultra",
                deviceName = "POCO F8 Ultra",
                model = "Poco F8 Ultra",
            ),
        )
    }

    @Test
    fun legacyHostnames_dropsNamesThatAlreadyMatch() {
        assertEquals(
            listOf("Unknown", "unknown"),
            SanitizedHostnameMigration.legacyHostnames(
                current = "poco_f8_ultra",
                deviceName = "poco_f8_ultra",
                model = "poco_f8_ultra",
            ),
        )
    }

    @Test
    fun isSafeDirName_rejectsPathElements() {
        assertFalse(SanitizedHostnameMigration.isSafeDirName(""))
        assertFalse(SanitizedHostnameMigration.isSafeDirName(".."))
        assertFalse(SanitizedHostnameMigration.isSafeDirName("a/b"))
        assertFalse(SanitizedHostnameMigration.isSafeDirName("a\\b"))
        assertTrue(SanitizedHostnameMigration.isSafeDirName("POCO F8 Ultra"))
        assertTrue(SanitizedHostnameMigration.isSafeDirName("poco_f8_ultra"))
    }
}
