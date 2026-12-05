// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream3

import java.util.concurrent.ConcurrentHashMap

open class CloudStreamApp {
    companion object {
        @PublishedApi
        internal val memoryStore = ConcurrentHashMap<String, Any>()

        fun <T : Any> getKeyClass(path: String, valueType: Class<T>): T? {
            val v = memoryStore[path] ?: return null
            return if (valueType.isInstance(v)) valueType.cast(v) else null
        }

        fun <T : Any> setKeyClass(path: String, value: T) {
            memoryStore[path] = value
        }

        fun <T> setKey(path: String, value: T) {
            if (value != null) memoryStore[path] = value else memoryStore.remove(path)
        }

        fun <T> setKey(folder: String, path: String, value: T) {
            val key = "$folder/$path"
            if (value != null) memoryStore[key] = value else memoryStore.remove(key)
        }

        inline fun <reified T : Any> getKey(path: String, defVal: T? = null): T? {
            val v = memoryStore[path] ?: return defVal
            return v as? T ?: defVal
        }

        inline fun <reified T : Any> getKey(folder: String, path: String, defVal: T? = null): T? {
            val v = memoryStore["$folder/$path"] ?: return defVal
            return v as? T ?: defVal
        }

        fun getKeys(folder: String): List<String>? {
            return memoryStore.keys().toList().filter { it.startsWith("$folder/") }
        }

        fun removeKey(path: String) {
            memoryStore.remove(path)
        }

        fun removeKeys(folder: String): Int? {
            val keys = memoryStore.keys().toList().filter { it.startsWith("$folder/") }
            keys.forEach { memoryStore.remove(it) }
            return keys.size
        }
    }
}
