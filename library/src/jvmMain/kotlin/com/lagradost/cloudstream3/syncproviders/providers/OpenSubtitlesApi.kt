// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream3.syncproviders.providers

class OpenSubtitlesApi {
    companion object {
        @JvmField
        val API_KEY: String = System.getenv("OPENSUBTITLES_API_KEY")?.trim().orEmpty()
        const val HOST = "https://api.opensubtitles.com/api/v1"
        const val TAG = "OPENSUBS"
        const val userAgent = "Cloudstream3 v0.2"
        val headers = buildMap {
            put("user-agent", userAgent)
            if (API_KEY.isNotEmpty()) put("Api-Key", API_KEY)
        }
    }
}
