// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream3.network

expect class TmdbAccess() {
    internal suspend fun fetch(path: String, params: Map<String, String>): String
}
