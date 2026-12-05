package com.lagradost.cloudstream4.plugins

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Extension repository metadata fetched from repository index or manifest
 */
@Serializable
data class Repository(
    @SerialName("iconUrl") val iconUrl: String? = null,
    @SerialName("name") val name: String,
    @SerialName("description") val description: String? = null,
    @SerialName("manifestVersion") val manifestVersion: Int = 1,
    @SerialName("pluginLists") val pluginLists: List<String> = emptyList(),
)

/**
 * Status values:
 * 0: Down
 * 1: Ok
 * 2: Slow
 * 3: Beta only
 */
@Serializable
data class SitePlugin(
    @SerialName("url") val url: String,
    @SerialName("status") val status: Int = 1,
    @SerialName("version") val version: Int = 1,
    @SerialName("apiVersion") val apiVersion: Int = 1,
    @SerialName("name") val name: String,
    @SerialName("internalName") val internalName: String,
    @SerialName("authors") val authors: List<String> = emptyList(),
    @SerialName("description") val description: String? = null,
    @SerialName("repositoryUrl") val repositoryUrl: String? = null,
    @SerialName("tvTypes") val tvTypes: List<String>? = null,
    @SerialName("language") val language: String? = null,
    @SerialName("iconUrl") val iconUrl: String? = null,
    @SerialName("fileSize") val fileSize: Long? = null,
    @SerialName("fileHash") val fileHash: String? = null,
    @SerialName("jarUrl") val jarUrl: String? = null,
    @SerialName("jarHash") val jarHash: String? = null,
    @SerialName("jarFileSize") val jarFileSize: Long? = null,
)

@Serializable
data class PluginMetadata(
    @SerialName("internalName") val internalName: String,
    @SerialName("url") val url: String?,
    @SerialName("isOnline") val isOnline: Boolean,
    @SerialName("filePath") val filePath: String,
    @SerialName("version") val version: Int,
)
