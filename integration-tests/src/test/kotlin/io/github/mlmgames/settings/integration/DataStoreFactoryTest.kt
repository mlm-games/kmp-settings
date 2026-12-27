package io.github.mlmgames.settings.integration

import androidx.datastore.preferences.core.PreferencesFileSerializer
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import io.github.mlmgames.settings.core.SettingsRepository
import io.github.mlmgames.settings.core.datastore.settingsCorruptionEvents
import io.github.mlmgames.settings.core.datastore.createSettingsDataStore
import io.github.mlmgames.settings.core.managers.MigrationManager
import io.github.mlmgames.settings.core.managers.MigrationResult
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout

class DataStoreFactoryTest {
    @Test
    fun reusesDataStoreForTheSameCanonicalPath() {
        val name = "cache-${UUID.randomUUID()}"

        assertSame(createSettingsDataStore(name), createSettingsDataStore(name))
    }

    @Test
    fun rejectsPathLikeNames() {
        assertFailsWith<IllegalArgumentException> {
            createSettingsDataStore("../settings")
        }
    }

    @Test
    fun recoversFromCorruptedSettingsFile() = runTest {
        val name = "corrupt-${UUID.randomUUID()}"
        val dataStore = createSettingsDataStore(name)
        val file = settingsFile(name)
        val corruptBytes = byteArrayOf(-1, -1, 0x0b, 0x00)
        try {
            file.writeBytes(corruptBytes)

            assertEquals(emptyPreferences(), dataStore.data.first())
            val corruption = withTimeout(2_000) {
                settingsCorruptionEvents.first { it.path == file.canonicalPath }
            }
            assertEquals(file.canonicalPath, corruption.path)
            assertEquals(emptyPreferences(), dataStore.data.first())
            assertEquals(emptyPreferences(), PreferencesFileSerializer.readFrom(file.inputStream()))

            val key = intPreferencesKey("recovered")
            dataStore.edit { it[key] = 7 }
            assertEquals(7, dataStore.data.first()[key])
        } finally {
            file.delete()
            file.parentFile?.delete()
        }
    }

    @Test
    fun migrationAndRepositoryResetToDefaultsAfterCorruption() = runTest {
        val name = "corrupt-migrate-${UUID.randomUUID()}"
        val dataStore = createSettingsDataStore(name)
        val file = settingsFile(name)
        try {
            file.writeBytes(byteArrayOf(-1, -1, 0x0b, 0x00))

            val migration = MigrationManager(dataStore, currentVersion = 1, schema = IntegrationSettingsSchema)
            assertEquals(MigrationResult.NoMigrationNeeded, migration.migrate())
            assertEquals(IntegrationSettings(), SettingsRepository(dataStore, IntegrationSettingsSchema).flow.first())
        } finally {
            file.delete()
            file.parentFile?.delete()
        }
    }

    private fun settingsFile(name: String): File {
        val os = System.getProperty("os.name").lowercase()
        val dir = when {
            os.contains("win") -> {
                val base = System.getenv("LOCALAPPDATA")
                    ?: System.getenv("APPDATA")
                    ?: "${System.getProperty("user.home")}\\AppData\\Local"
                File(base, name)
            }
            os.contains("mac") || os.contains("darwin") ->
                File(System.getProperty("user.home"), "Library/Application Support/$name")
            else -> {
                val dataHome = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
                    ?: "${System.getProperty("user.home")}/.local/share"
                File(dataHome, name)
            }
        }
        return File(dir, "$name.preferences_pb")
    }
}
