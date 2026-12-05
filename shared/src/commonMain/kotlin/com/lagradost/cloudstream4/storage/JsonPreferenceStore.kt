package com.lagradost.cloudstream4.storage

import com.mihon.common.preference.PreferenceData
import com.mihon.common.preference.PreferenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/**
 * A persistent, platform-agnostic implementation of [PreferenceStore] backed by a JSON file.
 * Compatible with Android, Desktop (Windows, Linux, macOS), and any JVM target.
 */
class JsonPreferenceStore(
    private val storageFile: File,
    private val json: Json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }
) : PreferenceStore {

    private val lock = Any()
    private val fileMutex = Mutex()
    private val memoryStore = ConcurrentHashMap<String, Any>()
    private val keyChangesFlow = MutableSharedFlow<String>(extraBufferCapacity = 64)

    init {
        loadFromDisk()
    }

    companion object {
        private const val TEMP_PREFIX = "prefs_"
        private const val TEMP_SUFFIX = ".tmp"
        private const val BACKUP_SUFFIX = ".bak"
        private const val STALE_TEMP_AGE_MS = 60_000L // 1 minute

        /**
         * Safely replaces [target] with [source] using NIO Files.move.
         * Attempts ATOMIC_MOVE with REPLACE_EXISTING first.
         * If AtomicMoveNotSupportedException is thrown, falls back to safe non-atomic
         * replacement with backup preservation to guarantee [target] is never lost.
         */
        internal fun defaultAtomicOrSafeReplace(source: File, target: File) {
            val sourcePath = source.toPath()
            val targetPath = target.toPath()
            val parent = target.parentFile ?: File(".")

            try {
                Files.move(
                    sourcePath,
                    targetPath,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (e: AtomicMoveNotSupportedException) {
                println("[JsonPreferenceStore] ATOMIC_MOVE not supported for ${target.absolutePath}; using non-atomic fallback with backup preservation: ${e.message}")
                fallbackSafeReplace(source, target, parent)
            }
        }

        internal fun fallbackSafeReplace(source: File, target: File, parent: File) {
            val backupFile = File(parent, "${target.name}$BACKUP_SUFFIX")
            val targetExists = target.exists()

            if (targetExists) {
                // Create backup of target before replacing
                Files.copy(target.toPath(), backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }

            try {
                Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                // Replacement succeeded, delete backup
                if (backupFile.exists()) {
                    backupFile.delete()
                }
            } catch (moveEx: Throwable) {
                // If move failed and target was damaged or missing, restore from backup
                if (targetExists && !target.exists() && backupFile.exists()) {
                    try {
                        Files.copy(backupFile.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    } catch (_: Throwable) {}
                }
                throw moveEx
            }
        }

        internal fun cleanupStaleTempFiles(parent: File) {
            try {
                val now = System.currentTimeMillis()
                parent.listFiles { file ->
                    file.isFile && file.name.startsWith(TEMP_PREFIX) && file.name.endsWith(TEMP_SUFFIX)
                }?.forEach { temp ->
                    if (now - temp.lastModified() > STALE_TEMP_AGE_MS) {
                        temp.delete()
                    }
                }
            } catch (_: Throwable) {
                // Ignored; best effort
            }
        }
    }

    internal var fileReplacer: (source: File, target: File) -> Unit = ::defaultAtomicOrSafeReplace
    internal var lastSaveError: Throwable? = null

    private fun loadFromDisk() {
        synchronized(lock) {
            try {
                val parent = storageFile.parentFile
                if (!storageFile.exists()) {
                    // Check if a backup file exists from an interrupted non-atomic fallback
                    if (parent != null) {
                        val backupFile = File(parent, "${storageFile.name}$BACKUP_SUFFIX")
                        if (backupFile.exists() && backupFile.length() > 0) {
                            try {
                                Files.copy(backupFile.toPath(), storageFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                                println("[JsonPreferenceStore] Restored ${storageFile.name} from backup file ${backupFile.name}")
                            } catch (_: Throwable) {}
                        }
                    }
                    if (!storageFile.exists()) {
                        parent?.mkdirs()
                        return
                    }
                }
                val content = storageFile.readText(Charsets.UTF_8)
                if (content.isBlank()) return

                val jsonElement = json.parseToJsonElement(content)
                if (jsonElement is JsonObject) {
                    for ((k, v) in jsonElement) {
                        val parsed = jsonElementToRaw(v)
                        if (parsed != null) {
                            memoryStore[k] = parsed
                        }
                    }
                }
            } catch (t: Throwable) {
                println("[JsonPreferenceStore] Error loading from ${storageFile.absolutePath}: ${t.message}")
            }
        }
    }

    internal fun saveToDiskSync() {
        synchronized(lock) {
            val parent = storageFile.parentFile ?: File(".")
            try {
                if (!parent.exists()) {
                    parent.mkdirs()
                }
                cleanupStaleTempFiles(parent)

                val jsonObject = buildJsonObject {
                    for ((k, v) in memoryStore) {
                        put(k, rawToJsonElement(v))
                    }
                }
                val rawJson = json.encodeToString(JsonObject.serializer(), jsonObject)

                val tempFile = File.createTempFile(TEMP_PREFIX, TEMP_SUFFIX, parent)
                try {
                    FileOutputStream(tempFile).use { fos ->
                        val writer = OutputStreamWriter(fos, Charsets.UTF_8)
                        writer.write(rawJson)
                        writer.flush()
                        try {
                            fos.fd.sync()
                        } catch (_: Throwable) {
                            // Some virtual or network filesystems don't support sync
                        }
                    }

                    fileReplacer(tempFile, storageFile)
                    lastSaveError = null
                } finally {
                    if (tempFile.exists()) {
                        try {
                            tempFile.delete()
                        } catch (_: Throwable) {}
                    }
                }
            } catch (t: Throwable) {
                lastSaveError = t
                println("[JsonPreferenceStore] Error writing to ${storageFile.absolutePath}: ${t.message}")
            }
        }
    }

    private fun jsonElementToRaw(element: JsonElement): Any? {
        return when (element) {
            is JsonPrimitive -> {
                if (element.isString) {
                    element.content
                } else {
                    element.booleanOrNull
                        ?: element.longOrNull
                        ?: element.intOrNull
                        ?: element.floatOrNull
                        ?: element.doubleOrNull
                        ?: element.content
                }
            }
            is JsonArray -> {
                element.mapNotNull {
                    if (it is JsonPrimitive) it.content else null
                }.toSet()
            }
            is JsonNull -> null
            is JsonObject -> element.toString()
        }
    }

    private fun rawToJsonElement(value: Any?): JsonElement {
        return when (value) {
            null -> JsonNull
            is Boolean -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is String -> JsonPrimitive(value)
            is Set<*> -> JsonArray(value.filterNotNull().map { JsonPrimitive(it.toString()) })
            is List<*> -> JsonArray(value.filterNotNull().map { JsonPrimitive(it.toString()) })
            else -> JsonPrimitive(value.toString())
        }
    }

    private fun putRaw(key: String, value: Any?) {
        if (value == null) {
            memoryStore.remove(key)
        } else {
            memoryStore[key] = value
        }
        keyChangesFlow.tryEmit(key)
        saveToDiskSync()
    }

    private fun getRaw(key: String): Any? = memoryStore[key]

    override fun getString(key: String, defaultValue: String): PreferenceData<String> {
        return JsonPreference(
            key = key,
            defaultValue = defaultValue,
            getter = { (getRaw(key) as? String) ?: defaultValue },
            setter = { putRaw(key, it) },
            deleter = { putRaw(key, null) },
            isSetCheck = { memoryStore.containsKey(key) },
            keyFlow = keyChangesFlow
        )
    }

    override fun getLong(key: String, defaultValue: Long): PreferenceData<Long> {
        return JsonPreference(
            key = key,
            defaultValue = defaultValue,
            getter = {
                when (val v = getRaw(key)) {
                    is Long -> v
                    is Number -> v.toLong()
                    is String -> v.toLongOrNull() ?: defaultValue
                    else -> defaultValue
                }
            },
            setter = { putRaw(key, it) },
            deleter = { putRaw(key, null) },
            isSetCheck = { memoryStore.containsKey(key) },
            keyFlow = keyChangesFlow
        )
    }

    override fun getInt(key: String, defaultValue: Int): PreferenceData<Int> {
        return JsonPreference(
            key = key,
            defaultValue = defaultValue,
            getter = {
                when (val v = getRaw(key)) {
                    is Int -> v
                    is Number -> v.toInt()
                    is String -> v.toIntOrNull() ?: defaultValue
                    else -> defaultValue
                }
            },
            setter = { putRaw(key, it) },
            deleter = { putRaw(key, null) },
            isSetCheck = { memoryStore.containsKey(key) },
            keyFlow = keyChangesFlow
        )
    }

    override fun getFloat(key: String, defaultValue: Float): PreferenceData<Float> {
        return JsonPreference(
            key = key,
            defaultValue = defaultValue,
            getter = {
                when (val v = getRaw(key)) {
                    is Float -> v
                    is Number -> v.toFloat()
                    is String -> v.toFloatOrNull() ?: defaultValue
                    else -> defaultValue
                }
            },
            setter = { putRaw(key, it) },
            deleter = { putRaw(key, null) },
            isSetCheck = { memoryStore.containsKey(key) },
            keyFlow = keyChangesFlow
        )
    }

    override fun getBoolean(key: String, defaultValue: Boolean): PreferenceData<Boolean> {
        return JsonPreference(
            key = key,
            defaultValue = defaultValue,
            getter = {
                when (val v = getRaw(key)) {
                    is Boolean -> v
                    is String -> v.toBooleanStrictOrNull() ?: defaultValue
                    else -> defaultValue
                }
            },
            setter = { putRaw(key, it) },
            deleter = { putRaw(key, null) },
            isSetCheck = { memoryStore.containsKey(key) },
            keyFlow = keyChangesFlow
        )
    }

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defaultValue: Set<String>): PreferenceData<Set<String>> {
        return JsonPreference(
            key = key,
            defaultValue = defaultValue,
            getter = {
                when (val v = getRaw(key)) {
                    is Set<*> -> v.filterIsInstance<String>().toSet()
                    is List<*> -> v.filterIsInstance<String>().toSet()
                    else -> defaultValue
                }
            },
            setter = { putRaw(key, it) },
            deleter = { putRaw(key, null) },
            isSetCheck = { memoryStore.containsKey(key) },
            keyFlow = keyChangesFlow
        )
    }

    override fun <T> getObjectFromString(
        key: String,
        defaultValue: T,
        serializer: (T) -> String,
        deserializer: (String) -> T
    ): PreferenceData<T> {
        return JsonPreference(
            key = key,
            defaultValue = defaultValue,
            getter = {
                val str = getRaw(key) as? String
                if (str != null) {
                    try {
                        deserializer(str)
                    } catch (_: Throwable) {
                        defaultValue
                    }
                } else {
                    defaultValue
                }
            },
            setter = { putRaw(key, serializer(it)) },
            deleter = { putRaw(key, null) },
            isSetCheck = { memoryStore.containsKey(key) },
            keyFlow = keyChangesFlow
        )
    }

    override fun <T> getObjectFromInt(
        key: String,
        defaultValue: T,
        serializer: (T) -> Int,
        deserializer: (Int) -> T
    ): PreferenceData<T> {
        return JsonPreference(
            key = key,
            defaultValue = defaultValue,
            getter = {
                val raw = getRaw(key)
                val intVal = when (raw) {
                    is Int -> raw
                    is Number -> raw.toInt()
                    is String -> raw.toIntOrNull()
                    else -> null
                }
                if (intVal != null) {
                    try {
                        deserializer(intVal)
                    } catch (_: Throwable) {
                        defaultValue
                    }
                } else {
                    defaultValue
                }
            },
            setter = { putRaw(key, serializer(it)) },
            deleter = { putRaw(key, null) },
            isSetCheck = { memoryStore.containsKey(key) },
            keyFlow = keyChangesFlow
        )
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T> getObjectSetFromStringSet(
        key: String,
        defaultValue: Set<T>,
        serializer: (T) -> String,
        deserializer: (String) -> T?
    ): PreferenceData<Set<T>> {
        return JsonPreference(
            key = key,
            defaultValue = defaultValue,
            getter = {
                val raw = getRaw(key)
                val set = when (raw) {
                    is Set<*> -> raw.filterIsInstance<String>()
                    is List<*> -> raw.filterIsInstance<String>()
                    else -> null
                }
                set?.mapNotNull { deserializer(it) }?.toSet() ?: defaultValue
            },
            setter = { set ->
                putRaw(key, set.map { serializer(it) }.toSet())
            },
            deleter = { putRaw(key, null) },
            isSetCheck = { memoryStore.containsKey(key) },
            keyFlow = keyChangesFlow
        )
    }

    override fun getAll(): Map<String, *> {
        return memoryStore.toMap()
    }

    private class JsonPreference<T>(
        private val key: String,
        private val defaultValue: T,
        private val getter: () -> T,
        private val setter: (T) -> Unit,
        private val deleter: () -> Unit,
        private val isSetCheck: () -> Boolean,
        private val keyFlow: Flow<String>
    ) : PreferenceData<T> {

        override fun key(): String = key

        override fun get(): T = getter()

        override fun set(value: T) = setter(value)

        override fun isSet(): Boolean = isSetCheck()

        override fun delete() = deleter()

        override fun defaultValue(): T = defaultValue

        override fun changes(): Flow<T> {
            return keyFlow
                .filter { it == key }
                .onStart { emit(key) }
                .map { get() }
                .distinctUntilChanged()
        }

        override fun stateIn(scope: CoroutineScope): StateFlow<T> {
            return changes().stateIn(scope, SharingStarted.Eagerly, get())
        }
    }
}
