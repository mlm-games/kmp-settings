@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package io.github.mlmgames.settings.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.Storage
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlin.concurrent.atomics.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

internal expect fun createPreferencesStorage(path: String): Storage<Preferences>

internal expect val dataStoreContext: CoroutineContext

internal expect fun canonicalDataStorePath(path: String): String?

data class SettingsCorruption(
    val path: String,
    val cause: CorruptionException,
)

private val corruptionEvents = MutableSharedFlow<SettingsCorruption>(
    replay = 1,
    extraBufferCapacity = 16,
    onBufferOverflow = BufferOverflow.DROP_OLDEST,
)

/** Most recent settings file that was unreadable and automatically replaced with defaults. */
val settingsCorruptionEvents: Flow<SettingsCorruption> = corruptionEvents.asSharedFlow()

private val dataStoreCache = AtomicReference<Map<String, DataStore<Preferences>>>(emptyMap())

internal fun createDataStore(producePath: () -> String): DataStore<Preferences> {
    val path = producePath()
    val canonicalPath = canonicalDataStorePath(path)
    if (canonicalPath == null) return buildDataStore(path)

    while (true) {
        val current = dataStoreCache.load()
        current[canonicalPath]?.let { return it }
        val created = buildDataStore(canonicalPath)
        if (dataStoreCache.compareAndSet(current, current + (canonicalPath to created))) {
            return created
        }
    }
}

internal fun buildDataStore(path: String): DataStore<Preferences> {
    val storage = createPreferencesStorage(path)
    return DataStore.Builder(
        storage = storage,
        context = dataStoreContext,
    )
        .setCorruptionHandler(ReplaceFileCorruptionHandler { cause ->
            corruptionEvents.tryEmit(SettingsCorruption(path = path, cause = cause))
            emptyPreferences()
        })
        .build()
}

internal fun requireSafeDataStoreName(name: String) {
    require(name.isNotBlank()) { "DataStore name must not be blank" }
    require(name != "." && name != "..") { "DataStore name must not be a path traversal segment" }
    require(name.none { it == '/' || it == '\\' || it.code < 0x20 }) {
        "DataStore name must be a single path segment"
    }
    require(!(name.length >= 2 && name[1] == ':' && name[0].isLetter())) {
        "DataStore name must not be an absolute path"
    }
}
