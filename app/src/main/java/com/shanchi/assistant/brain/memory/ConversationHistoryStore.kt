package com.shanchi.assistant.brain.memory

import android.content.Context
import com.shanchi.assistant.core.model.ConversationEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Lightweight JSON persistence for recent conversation history in app-private storage.
 */
class ConversationHistoryStore(
    context: Context,
    private val maxStoredEntries: Int = DEFAULT_MAX_STORED_ENTRIES
) {
    private val storeFile = File(context.filesDir, FILE_NAME)
    private val mutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun load(): List<ConversationEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!storeFile.exists()) return@withLock emptyList()
            runCatching {
                val raw = storeFile.readText()
                if (raw.isBlank()) {
                    emptyList()
                } else {
                    json.decodeFromString<List<ConversationEntry>>(raw)
                        .take(maxStoredEntries)
                }
            }.getOrDefault(emptyList())
        }
    }

    suspend fun save(entries: List<ConversationEntry>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val trimmed = entries.take(maxStoredEntries)
                val tmp = File(storeFile.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(json.encodeToString(trimmed))
                if (!tmp.renameTo(storeFile)) {
                    storeFile.writeText(json.encodeToString(trimmed))
                    tmp.delete()
                }
            }
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                if (storeFile.exists()) {
                    storeFile.delete()
                }
            }
        }
    }

    companion object {
        private const val FILE_NAME = "conversation_history.json"
        const val DEFAULT_MAX_STORED_ENTRIES = 30
    }
}
