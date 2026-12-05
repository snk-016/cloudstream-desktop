package com.lagradost.cloudstream4.accounts

import com.lagradost.cloudstream3.plugins.ProviderSetting
import com.lagradost.cloudstream3.plugins.ProviderSettings
import com.lagradost.cloudstream3.plugins.ProviderSettingsSchema
import com.lagradost.cloudstream3.plugins.ProviderSettingsSection
import java.awt.Desktop
import java.awt.EventQueue
import java.io.File
import java.net.URI
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Host-approved identity-only integration for reviewed YouTube package digests. */
internal class YoutubeAccountSettings private constructor(private val account: DesktopAccount) : ProviderSettings {
    override fun describeSettings() = ProviderSettingsSchema(1, listOf(
        ProviderSettingsSection("account", "Google account", null, listOf(
            ProviderSetting.Status("connection", "Account"),
            ProviderSetting.Status("renewal", "Authorization status"),
            ProviderSetting.Switch("remember", "Remember account on this device", false),
            ProviderSetting.Action("signin", "Sign in with Google"),
            ProviderSetting.Action("reauthorize", "Reauthorize"),
            ProviderSetting.Action("signout", "Sign out and remove local authorization"),
            ProviderSetting.Action("revoke", "Disconnect and revoke Google authorization"),
        )),
    ))

    override fun applySettings(section: String, values: Map<String, String>) {
        account.setRemember(values["remember"] == "true")
    }

    override fun performSettingsAction(section: String, action: String, values: Map<String, String>) {
        when (action) {
            "signin" -> account.signIn(false)
            "reauthorize" -> account.signIn(true)
            "signout" -> account.signOut(false)
            "revoke" -> account.signOut(true)
        }
    }

    override fun settingsStatus(section: String, key: String) =
        if (key == "connection") account.connection.label else account.renewal

    fun close() = account.close()
    fun remove() = account.signOut(false)

    companion object {
        private val approvedArtifacts = setOf(
            "4efc27171082c1194c773787de504069371a8beaf6df8bd3c3bff822e5cbf225",
            "71638b5e85522a572914b2f88ecf55edb91f42124d42ecd9a7c28ceaa4619776",
        )
        private const val ENTRY_POINT = "com.youtube.YoutubeTokenPlugin"

        fun matches(entryPoint: String, digest: () -> String): Boolean =
            entryPoint == ENTRY_POINT && digest() in approvedArtifacts

        @Serializable
        private class Configuration(val repository: String, val clientId: String)

        fun open(configDir: File, owner: String, packageIdentity: String): YoutubeAccountSettings {
            val configFile = File(configDir, "youtube-google-oauth.json")
            val config = runCatching {
                if (configFile.length() !in 1..8192) null
                else Json.decodeFromString<Configuration>(configFile.readText())
            }.getOrNull()
            val fixtureOrigin = System.getProperty("cloudstream.acceptance.youtubeOAuthOrigin")
            val fixture = fixtureOrigin?.let { value ->
                runCatching { URI.create(value) }.getOrNull()?.takeIf {
                    it.scheme == "http" && it.host == "127.0.0.1" && it.port in 1..65535 &&
                        it.rawAuthority == "127.0.0.1:${it.port}" &&
                        it.rawPath.isEmpty() && it.rawQuery == null && it.rawFragment == null
                }
            }
            val configurationIssue = when {
                fixtureOrigin != null -> if (fixture != null && digest("$fixture/repo.json") == owner) null
                    else "The test OAuth configuration does not match this installation."
                !configFile.exists() -> "Add an authorized Google Desktop OAuth client in youtube-google-oauth.json and restart CloudStream."
                config == null || !config.clientId.matches(Regex("[A-Za-z0-9._-]{1,180}\\.apps\\.googleusercontent\\.com")) ->
                    "Check the Desktop client ID and file format in youtube-google-oauth.json, then restart CloudStream."
                digest(config.repository) != owner ->
                    "The repository in youtube-google-oauth.json must match the installed YouTube package. Restart CloudStream after editing."
                else -> null
            }
            val oauth = when {
                configurationIssue != null -> null
                fixture != null -> DesktopOAuth(
                    "fixture-client", fixture.resolve("/authorize"), fixture.resolve("/token"),
                    fixture.resolve("/revoke"), fixture.resolve("/keys"), setOf(fixture.toString()),
                    openBrowser = { uri -> fixtureBrowser(configDir, uri) },
                )
                config != null -> DesktopOAuth(
                    config.clientId, URI("https://accounts.google.com/o/oauth2/v2/auth"),
                    URI("https://oauth2.googleapis.com/token"), URI("https://oauth2.googleapis.com/revoke"),
                    URI("https://www.googleapis.com/oauth2/v3/certs"),
                    setOf("https://accounts.google.com", "accounts.google.com"),
                    System.getenv("CLOUDSTREAM_GOOGLE_DESKTOP_CLIENT_SECRET")?.takeIf(String::isNotBlank),
                    ::systemBrowser,
                )
                else -> null
            }
            val client = if (fixture != null) "fixture:$fixture" else config?.clientId.orEmpty()
            val identity = digest("youtube-account/${configDir.canonicalPath}/$packageIdentity/$client")
            val store = credentialStore(File(configDir, "oauth-credentials"), identity)
            return YoutubeAccountSettings(DesktopAccount(oauth, store, configurationIssue = configurationIssue))
        }

        private fun fixtureBrowser(configDir: File, uri: URI) {
            val browser = System.getProperty("cloudstream.acceptance.youtubeFixtureBrowser")?.let(::File)
            if (browser == null) {
                systemBrowser(uri)
                return
            }
            val fixtureProfile = File(configDir, "oauth-fixture-browser").canonicalFile
            require(browser.isAbsolute && browser.isFile)
            ProcessBuilder(
                browser.path, "--user-data-dir=${fixtureProfile.path}", "--no-first-run",
                "--no-default-browser-check", "--disable-background-networking", "--disable-sync",
                "--proxy-server=http://127.0.0.1:1", "--proxy-bypass-list=127.0.0.1", "--new-window",
                uri.toString(),
            ).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        }

        private fun systemBrowser(uri: URI) {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                if (EventQueue.isDispatchThread()) Desktop.getDesktop().browse(uri)
                else EventQueue.invokeAndWait { Desktop.getDesktop().browse(uri) }
            } else {
                check(System.getProperty("os.name").startsWith("Linux"))
                ProcessBuilder("xdg-open", uri.toString()).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start()
            }
        }

        private fun digest(value: String) = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
