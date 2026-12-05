// SPDX-License-Identifier: GPL-3.0-or-later
package com.lagradost.sdkfixture

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.plugins.BasePlugin

class FixturePlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(FixtureProvider())
    }
}

class FixtureProvider : MainAPI() {
    override var name = "SDK fixture"
    override var mainUrl = "https://fixture.invalid"
    override val supportedTypes = setOf(TvType.Movie)

    override suspend fun search(query: String) = listOf(
        newMovieSearchResponse("SDK fixture: $query", "$mainUrl/sample", TvType.Movie),
    )
}
