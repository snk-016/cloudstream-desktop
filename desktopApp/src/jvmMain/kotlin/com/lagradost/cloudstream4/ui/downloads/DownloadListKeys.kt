package com.lagradost.cloudstream4.ui.downloads

/** One LazyColumn contains both sections; grouping/expansion IDs stay section-independent. */
internal enum class DownloadListSection { Active, Completed }

internal fun downloadListKey(section: DownloadListSection, entryId: String): String =
    "${section.name}:$entryId"
