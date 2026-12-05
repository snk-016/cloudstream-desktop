// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.storage

import com.lagradost.cloudstream4.viewmodels.SearchHistoryItem
import com.lagradost.cloudstream4.viewmodels.SearchHistoryProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Serialized container for search history persistence.
 */
@Serializable
data class DesktopSearchHistoryState(
    val items: List<SearchHistoryItem> = emptyList()
)

/**
 * Thread-safe persistent Search History Manager for Desktop JVM targets.
 * Backed by JSON file persistence, atomic writes, and deduplication.
 */
class DesktopSearchHistoryManager(
    val persistenceFile: File = File(PlatformPaths.appDir, "search_history.json"),
    val maxHistoryItems: Int = 15,
    private val json: Json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }
) : SearchHistoryProvider {

    private val lock = Any()
    private val _historyFlow = MutableStateFlow<List<SearchHistoryItem>>(emptyList())
    val historyFlow: StateFlow<List<SearchHistoryItem>> = _historyFlow.asStateFlow()

    init {
        loadFromDisk()
    }

    private fun loadFromDisk() {
        synchronized(lock) {
            try {
                if (!persistenceFile.exists()) {
                    _historyFlow.value = emptyList()
                    return
                }
                val text = persistenceFile.readText(Charsets.UTF_8)
                if (text.isBlank()) {
                    _historyFlow.value = emptyList()
                    return
                }
                val parsed = json.decodeFromString(DesktopSearchHistoryState.serializer(), text)
                _historyFlow.value = parsed.items.take(maxHistoryItems)
            } catch (t: Throwable) {
                println("[DesktopSearchHistoryManager] Error loading history from ${persistenceFile.absolutePath}: ${t.message}")
                _historyFlow.value = emptyList()
            }
        }
    }

    private fun persistSync(items: List<SearchHistoryItem>) {
        synchronized(lock) {
            try {
                val parent = persistenceFile.parentFile ?: PlatformPaths.appDir
                parent.mkdirs()
                val state = DesktopSearchHistoryState(items = items)
                val text = json.encodeToString(DesktopSearchHistoryState.serializer(), state)
                val tempFile = File.createTempFile("history_", ".tmp", parent)
                tempFile.writeText(text, Charsets.UTF_8)
                if (!tempFile.renameTo(persistenceFile)) {
                    persistenceFile.delete()
                    tempFile.renameTo(persistenceFile)
                }
            } catch (t: Throwable) {
                println("[DesktopSearchHistoryManager] Error writing history to ${persistenceFile.absolutePath}: ${t.message}")
            }
        }
    }

    override fun getHistory(): List<SearchHistoryItem> {
        return _historyFlow.value
    }

    override fun addQuery(query: String) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val existing = _historyFlow.value
            val filtered = existing.filterNot { it.query.equals(trimmed, ignoreCase = true) }
            val updated = (listOf(SearchHistoryItem(query = trimmed, timestamp = now)) + filtered).take(maxHistoryItems)
            _historyFlow.value = updated
            persistSync(updated)
        }
    }

    override fun removeQuery(query: String) {
        val trimmed = query.trim()
        synchronized(lock) {
            val existing = _historyFlow.value
            val updated = existing.filterNot { it.query.equals(trimmed, ignoreCase = true) }
            if (updated.size != existing.size) {
                _historyFlow.value = updated
                persistSync(updated)
            }
        }
    }

    override fun clearHistory() {
        synchronized(lock) {
            if (_historyFlow.value.isNotEmpty()) {
                _historyFlow.value = emptyList()
                persistSync(emptyList())
            }
        }
    }
}
