package com.lagradost.cloudstream4.player

import com.lagradost.cloudstream4.library.DesktopLibraryItem
import com.lagradost.cloudstream4.library.DesktopLibraryManager
import com.lagradost.cloudstream4.library.DesktopWatchStatus
import com.lagradost.cloudstream4.player.ipc.MockMpvIpcTransport
import com.lagradost.cloudstream4.player.ipc.MpvPlaybackProgress
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ExternalPlayerManagerTest {

    @Test
    fun testExternalPlayerConfigSerializationAndPersistence() {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)

            // Verify initial defaults
            val initial = manager.config.value
            assertEquals(ExternalPlayerType.SYSTEM_DEFAULT, initial.playerType)
            assertTrue(initial.passHttpHeaders)
            assertTrue(initial.downloadSubtitles)

            // Update configuration
            val updated = ExternalPlayerConfig(
                playerType = ExternalPlayerType.MPV_ORIGINAL,
                customExecutablePath = "C:\\Custom\\mpv.exe",
                customArgumentsTemplate = "--geometry=1280x720 {url}",
                passHttpHeaders = false,
                downloadSubtitles = false
            )
            manager.updateConfig(updated)

            // Reload via fresh manager instance reading from the same file
            val storeReloaded = JsonPreferenceStore(tempFile)
            val managerReloaded = ExternalPlayerManager(storeReloaded)
            val loaded = managerReloaded.config.value

            assertEquals(ExternalPlayerType.MPV_ORIGINAL, loaded.playerType)
            assertEquals("C:\\Custom\\mpv.exe", loaded.customExecutablePath)
            assertEquals("--geometry=1280x720 {url}", loaded.customArgumentsTemplate)
            assertFalse(loaded.passHttpHeaders)
            assertFalse(loaded.downloadSubtitles)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testArgumentTokenization() {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)

            val cmd = """--title="My Video: Episode 1" --force-window=immediate "https://stream.example.com/video.mp4""""
            val tokens = manager.tokenizeArguments(cmd)

            assertEquals(3, tokens.size)
            assertEquals("--title=My Video: Episode 1", tokens[0])
            assertEquals("--force-window=immediate", tokens[1])
            assertEquals("https://stream.example.com/video.mp4", tokens[2])
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testPlaceholderSubstitutionAndDiscreteTokens() {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)

            val exe = File("C:\\Program Files\\mpv.net\\mpvnet.exe")
            val cfg = ExternalPlayerConfig(
                playerType = ExternalPlayerType.MPV_NET,
                customArgumentsTemplate = "--title=\"{title}\" --user-agent=\"{user_agent}\" {url}",
                passHttpHeaders = false,
                downloadSubtitles = false
            )

            val item = MediaItem(
                url = "https://example.com/stream.m3u8",
                title = "Test Show S01E01",
                headers = mapOf("User-Agent" to "CloudStreamDesktop/1.0")
            )

            val tokens = manager.buildExecutionTokens(exe, cfg, item)

            assertEquals(exe.absolutePath, tokens[0])
            assertTrue("Should contain title token", tokens.any { it == "--title=Test Show S01E01" })
            assertTrue("Should contain user agent token", tokens.any { it == "--user-agent=CloudStreamDesktop/1.0" })
            assertTrue("Should contain stream url", tokens.contains("https://example.com/stream.m3u8"))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testSensitiveHeadersRedactedInLogging() {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)

            val sensitiveToken = "Bearer secret_jwt_token_12345"
            val sensitiveCookie = "session_id=super_secret_cookie_abcdef"

            val headers = mapOf(
                "Authorization" to sensitiveToken,
                "Cookie" to sensitiveCookie,
                "User-Agent" to "SafeUserAgent/1.0"
            )

            val tokens = listOf(
                "mpvnet.exe",
                "--http-header-fields=Authorization: $sensitiveToken",
                "--http-header-fields=Cookie: $sensitiveCookie",
                "--user-agent=SafeUserAgent/1.0",
                "https://example.com/video.mp4"
            )

            val logOutput = manager.sanitizeCommandForLogging("mpvnet.exe", tokens, headers)

            // Strictly verify sensitive data is NOT present in logOutput
            assertFalse("Log must not contain sensitive token", logOutput.contains("secret_jwt_token_12345"))
            assertFalse("Log must not contain sensitive cookie", logOutput.contains("super_secret_cookie_abcdef"))
            assertTrue("Log should contain [REDACTED]", logOutput.contains("[REDACTED]"))
            assertTrue("Log should preserve safe user agent", logOutput.contains("SafeUserAgent/1.0"))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testSubtitleArgumentInjection() {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)

            val exe = File("C:\\Program Files\\mpv\\mpv.exe")
            val cfg = ExternalPlayerConfig(
                playerType = ExternalPlayerType.MPV_ORIGINAL,
                customArgumentsTemplate = "--force-window {url}",
                passHttpHeaders = false,
                downloadSubtitles = true
            )

            val item = MediaItem(
                url = "https://example.com/video.mp4",
                title = "Test",
                subtitles = listOf(SubtitleTrack(id = "1", name = "English", language = "en", uri = "https://example.com/sub.srt"))
            )

            val dummySubPath = "C:\\Users\\User\\AppData\\Local\\CloudStream\\cache\\subtitles\\Test_1.srt"
            val tokens = manager.buildExecutionTokens(exe, cfg, item, localSubtitlePath = dummySubPath)

            assertTrue("Should inject --sub-file flag", tokens.any { it == "--sub-file=$dummySubPath" })
            assertTrue("Should contain video url", tokens.contains("https://example.com/video.mp4"))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testMissingCustomExecutableReportsErrorWithoutCrashing() = runBlocking {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)

            manager.updateConfig(
                ExternalPlayerConfig(
                    playerType = ExternalPlayerType.CUSTOM,
                    customExecutablePath = "C:\\NonExistentDirectory\\fake_player_binary.exe"
                )
            )

            val item = MediaItem(url = "https://example.com/test.mp4")
            val result = manager.launch(item)

            assertTrue("Launch must fail gracefully", result is ExternalPlayerLaunchResult.Error)
            val error = result as ExternalPlayerLaunchResult.Error
            assertTrue(error.message.contains("not found"))
            assertEquals(ExternalPlayerLaunchState.ERROR, manager.state.value)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testStateProgressionDefaultsToIdle() {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)

            assertEquals(ExternalPlayerLaunchState.IDLE, manager.state.value)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testPlayerTypeSwitchingAndPersistenceAcrossAllBackends() {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)

            val backends = listOf(
                ExternalPlayerType.SYSTEM_DEFAULT,
                ExternalPlayerType.MPV_NET,
                ExternalPlayerType.MPV_ORIGINAL,
                ExternalPlayerType.VLC,
                ExternalPlayerType.CUSTOM
            )

            for (backend in backends) {
                manager.updateConfig(manager.config.value.copy(playerType = backend))
                assertEquals(backend, manager.config.value.playerType)

                // Verify immediate disk persistence by reloading with fresh instance
                val reloadedStore = JsonPreferenceStore(tempFile)
                val reloadedManager = ExternalPlayerManager(reloadedStore)
                assertEquals(backend, reloadedManager.config.value.playerType)
            }
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testHarmlessCustomExecutableConfigurationAndArgumentTemplate() {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)

            val harmlessPath = "C:\\Windows\\System32\\cmd.exe"
            val customTemplate = "--title=\"{title}\" {url}"
            manager.updateConfig(
                ExternalPlayerConfig(
                    playerType = ExternalPlayerType.CUSTOM,
                    customExecutablePath = harmlessPath,
                    customArgumentsTemplate = customTemplate,
                    passHttpHeaders = false,
                    downloadSubtitles = true
                )
            )

            val reloadedStore = JsonPreferenceStore(tempFile)
            val reloadedManager = ExternalPlayerManager(reloadedStore)
            val cfg = reloadedManager.config.value

            assertEquals(ExternalPlayerType.CUSTOM, cfg.playerType)
            assertEquals(harmlessPath, cfg.customExecutablePath)
            assertEquals(customTemplate, cfg.customArgumentsTemplate)
            assertFalse(cfg.passHttpHeaders)
            assertTrue(cfg.downloadSubtitles)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testMissingExecutableForNonCustomPlayerReportsCleanError() = runBlocking {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)

            // When MPV_ORIGINAL or VLC is selected on an environment where they are not installed
            manager.updateConfig(
                ExternalPlayerConfig(
                    playerType = ExternalPlayerType.MPV_ORIGINAL
                )
            )

            val detected = manager.detectExecutable(ExternalPlayerType.MPV_ORIGINAL)
            if (detected == null) {
                val item = MediaItem(url = "https://example.com/stream.mp4", title = "Test")
                val result = manager.launch(item)

                assertTrue("Must return error when player binary is absent", result is ExternalPlayerLaunchResult.Error)
                val error = result as ExternalPlayerLaunchResult.Error
                assertTrue(error.message.contains("not found on system"))
                assertEquals(ExternalPlayerLaunchState.ERROR, manager.state.value)
            }
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testStartPausedInjectedWhenEnabledInPreferences() {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            store.getBoolean("player_start_paused_key", false).set(true)
            val manager = ExternalPlayerManager(store)

            val exeMpv = File("C:\\Program Files\\mpv\\mpv.exe")
            val cfgMpv = ExternalPlayerConfig(playerType = ExternalPlayerType.MPV_ORIGINAL)
            val item = MediaItem(url = "https://example.com/video.mp4")

            val tokensMpv = manager.buildExecutionTokens(exeMpv, cfgMpv, item)
            assertTrue("MPV command tokens must contain --pause flag", tokensMpv.contains("--pause"))

            val exeVlc = File("C:\\Program Files\\VideoLAN\\VLC\\vlc.exe")
            val cfgVlc = ExternalPlayerConfig(playerType = ExternalPlayerType.VLC)
            val tokensVlc = manager.buildExecutionTokens(exeVlc, cfgVlc, item)
            assertTrue("VLC command tokens must contain --start-paused flag", tokensVlc.contains("--start-paused"))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testBlankCustomExecutablePathReportsClearError() = runBlocking {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)

            manager.updateConfig(
                ExternalPlayerConfig(
                    playerType = ExternalPlayerType.CUSTOM,
                    customExecutablePath = "   "
                )
            )

            val item = MediaItem(url = "https://example.com/test.mp4")
            val result = manager.launch(item)

            assertTrue("Launch must fail cleanly for blank custom path", result is ExternalPlayerLaunchResult.Error)
            val error = result as ExternalPlayerLaunchResult.Error
            assertTrue("Message must guide user to configure path", error.message.contains("not configured"))
            assertEquals(ExternalPlayerLaunchState.ERROR, manager.state.value)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testExternalPlayerStopAndCloseLifecycle() {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)

            // Calling stop when idle should be graceful no-op
            manager.stop()
            assertEquals(ExternalPlayerLaunchState.IDLE, manager.state.value)

            // Calling close should cleanly teardown without exceptions
            manager.close()
            assertEquals(ExternalPlayerLaunchState.IDLE, manager.state.value)

            // Calling stop again after close should remain idempotent
            manager.stop()
            assertEquals(ExternalPlayerLaunchState.IDLE, manager.state.value)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testDynamicPipeArgumentGenerationForMpv() {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)
            val exe = File("C:\\Program Files\\mpv\\mpv.exe")
            val cfg = ExternalPlayerConfig(playerType = ExternalPlayerType.MPV_ORIGINAL)
            val item = MediaItem(url = "https://example.com/video.mp4")
            val pipeTarget = "\\\\.\\pipe\\cs_test_pipe_mpv"

            val tokens = manager.buildExecutionTokens(exe, cfg, item, ipcPipeTarget = pipeTarget)
            assertTrue(
                "MPV command tokens must contain --input-ipc-server flag",
                tokens.contains("--input-ipc-server=$pipeTarget")
            )
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testDynamicPipeArgumentGenerationForMpvNet() {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)
            val exe = File("C:\\Users\\User\\AppData\\Local\\Programs\\mpv.net\\mpvnet.exe")
            val cfg = ExternalPlayerConfig(playerType = ExternalPlayerType.MPV_NET)
            val item = MediaItem(url = "https://example.com/video.mp4")
            val pipeTarget = "\\\\.\\pipe\\cs_test_pipe_mpvnet"

            val tokens = manager.buildExecutionTokens(exe, cfg, item, ipcPipeTarget = pipeTarget)
            assertTrue(
                "mpv.net command tokens must contain --input-ipc-server flag",
                tokens.contains("--input-ipc-server=$pipeTarget")
            )
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testUnsupportedPlayerDoesNotReceiveIpcArgument() {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)
            val pipeTarget = "\\\\.\\pipe\\cs_test_pipe_forbidden"
            val item = MediaItem(url = "https://example.com/video.mp4")

            val unsupportedTypes = listOf(
                ExternalPlayerType.VLC to File("C:\\Program Files\\VideoLAN\\VLC\\vlc.exe"),
                ExternalPlayerType.SYSTEM_DEFAULT to File("explorer.exe"),
                ExternalPlayerType.CUSTOM to File("C:\\Custom\\player.exe")
            )

            for ((playerType, exe) in unsupportedTypes) {
                assertFalse("Player $playerType must not support IPC", manager.isIpcSupported(playerType))
                val cfg = ExternalPlayerConfig(playerType = playerType)
                val tokens = manager.buildExecutionTokens(exe, cfg, item, ipcPipeTarget = pipeTarget)
                assertFalse(
                    "Player $playerType must NEVER receive --input-ipc-server flag",
                    tokens.any { it.startsWith("--input-ipc-server=") }
                )
            }
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testUniqueSessionIdentifiersAndIpcSupportCheck() {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val manager = ExternalPlayerManager(store)

            assertTrue(manager.isIpcSupported(ExternalPlayerType.MPV_NET))
            assertTrue(manager.isIpcSupported(ExternalPlayerType.MPV_ORIGINAL))
            assertFalse(manager.isIpcSupported(ExternalPlayerType.VLC))
            assertFalse(manager.isIpcSupported(ExternalPlayerType.SYSTEM_DEFAULT))
            assertFalse(manager.isIpcSupported(ExternalPlayerType.CUSTOM))

            val targets = (1..100).map { manager.generateIpcServerTarget() }.toSet()
            assertEquals("All 100 generated pipe targets must be unique", 100, targets.size)
            assertTrue(
                "Pipe targets must contain cs_ipc_",
                targets.all { it.contains("cs_ipc_") }
            )
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testStaleSessionUpdateRejection() = runBlocking {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        val libFile = File.createTempFile("cs_lib_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val libraryManager = DesktopLibraryManager(libFile)
            val mockTransport = MockMpvIpcTransport()
            val manager = ExternalPlayerManager(
                preferenceStore = store,
                libraryManager = libraryManager,
                transportFactory = { mockTransport }
            )

            val staleSessionId = manager.currentSessionId + 999L
            val item = MediaItem(url = "https://example.com/test.mp4", mediaId = "test:1")

            manager.startIpcSession(staleSessionId, "mock_pipe", item)

            assertFalse("Mock transport must not be connected for stale session", mockTransport.isConnected)
            assertNull("No progress should be recorded for stale session", manager.currentIpcProgress.value)
            assertNull("Library must not have entry for stale session", libraryManager.getItem("test:1"))
        } finally {
            tempFile.delete()
            libFile.delete()
        }
    }

    @Test
    fun testIpcConnectionFailureDoesNotThrowOrCrash() = runBlocking {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        val libFile = File.createTempFile("cs_lib_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val libraryManager = DesktopLibraryManager(libFile)
            val mockTransport = MockMpvIpcTransport().apply {
                shouldConnectSucceed = false
            }
            val manager = ExternalPlayerManager(
                preferenceStore = store,
                libraryManager = libraryManager,
                transportFactory = { mockTransport }
            )

            val item = MediaItem(url = "https://example.com/test.mp4", mediaId = "test:fail")
            manager.startIpcSession(manager.currentSessionId, "mock_pipe", item)

            assertNull("Progress must remain null when IPC fails to connect", manager.currentIpcProgress.value)
        } finally {
            tempFile.delete()
            libFile.delete()
        }
    }

    @Test
    fun testStartIpcSessionSuccessfulProgressSynchronization() = runBlocking {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        val libFile = File.createTempFile("cs_lib_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val libraryManager = DesktopLibraryManager(libFile)
            val mockTransport = MockMpvIpcTransport()
            val testScope = CoroutineScope(Dispatchers.IO)

            val manager = ExternalPlayerManager(
                preferenceStore = store,
                libraryManager = libraryManager,
                transportFactory = { mockTransport }
            )

            val mediaId = "provider:https://example.com/movie"
            libraryManager.setStatus(
                DesktopLibraryItem(
                    id = mediaId,
                    title = "Test Movie",
                    url = "https://example.com/movie",
                    apiName = "provider",
                    status = DesktopWatchStatus.WATCHING
                ),
                DesktopWatchStatus.WATCHING
            )

            val item = MediaItem(
                url = "https://example.com/stream.mp4",
                title = "Test Movie",
                mediaId = mediaId,
                episodeKey = "s1e1",
                apiName = "provider"
            )

            val responderJob = testScope.launch {
                try {
                    while (isActive) {
                        val line = mockTransport.awaitSentLine(timeoutMillis = 500L) ?: continue
                        val reqId = Regex(""""request_id"\s*:\s*(\d+)""").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 1L
                        val response = when {
                            line.contains("\"time-pos\"") -> """{"data": 60.0, "request_id": $reqId, "error": "success"}"""
                            line.contains("\"duration\"") -> """{"data": 120.0, "request_id": $reqId, "error": "success"}"""
                            line.contains("\"pause\"") -> """{"data": false, "request_id": $reqId, "error": "success"}"""
                            line.contains("\"eof-reached\"") -> """{"data": false, "request_id": $reqId, "error": "success"}"""
                            else -> """{"data": null, "request_id": $reqId, "error": "success"}"""
                        }
                        mockTransport.simulateServerResponse(response)
                    }
                } catch (_: Throwable) {}
            }

            // Launch session in background
            val sessionJob = testScope.launch {
                manager.startIpcSession(manager.currentSessionId, "mock_pipe", item)
            }

            // Wait until progress arrives in library
            withTimeout(8000L) {
                while (libraryManager.getItem(mediaId)?.progress == null) {
                    delay(50)
                }
            }

            val savedItem = libraryManager.getItem(mediaId)
            assertNotNull(savedItem)
            assertNotNull(savedItem?.progress)
            assertEquals(60000L, savedItem?.progress?.positionMillis)
            assertEquals(120000L, savedItem?.progress?.durationMillis)
            assertEquals(0.5f, savedItem?.progress?.calculateProgressRatio() ?: 0f, 0.01f)

            // Terminate session cleanly
            mockTransport.simulateEof()
            sessionJob.join()
            responderJob.cancel()
            testScope.cancel()
        } finally {
            tempFile.delete()
            libFile.delete()
        }
    }

    @Test
    fun testCompletionAt95PercentThreshold() = runBlocking {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        val libFile = File.createTempFile("cs_lib_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val libraryManager = DesktopLibraryManager(libFile)
            val mockTransport = MockMpvIpcTransport()
            val testScope = CoroutineScope(Dispatchers.IO)

            val manager = ExternalPlayerManager(
                preferenceStore = store,
                libraryManager = libraryManager,
                transportFactory = { mockTransport }
            )

            val mediaId = "provider:https://example.com/show"
            val epKey = "s1e1"
            libraryManager.setStatus(
                DesktopLibraryItem(
                    id = mediaId,
                    title = "Test Show",
                    url = "https://example.com/show",
                    apiName = "provider",
                    status = DesktopWatchStatus.WATCHING
                ),
                DesktopWatchStatus.WATCHING
            )

            val item = MediaItem(
                url = "https://example.com/stream.mp4",
                title = "Test Show S01E01",
                mediaId = mediaId,
                episodeKey = epKey,
                apiName = "provider"
            )

            // 96 seconds out of 100 seconds (96% >= 95% threshold)
            val responderJob = testScope.launch {
                try {
                    while (isActive) {
                        val line = mockTransport.awaitSentLine(timeoutMillis = 500L) ?: continue
                        val reqId = Regex(""""request_id"\s*:\s*(\d+)""").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 1L
                        val response = when {
                            line.contains("\"time-pos\"") -> """{"data": 96.0, "request_id": $reqId, "error": "success"}"""
                            line.contains("\"duration\"") -> """{"data": 100.0, "request_id": $reqId, "error": "success"}"""
                            line.contains("\"pause\"") -> """{"data": false, "request_id": $reqId, "error": "success"}"""
                            line.contains("\"eof-reached\"") -> """{"data": false, "request_id": $reqId, "error": "success"}"""
                            else -> """{"data": null, "request_id": $reqId, "error": "success"}"""
                        }
                        mockTransport.simulateServerResponse(response)
                    }
                } catch (_: Throwable) {}
            }

            val sessionJob = testScope.launch {
                manager.startIpcSession(manager.currentSessionId, "mock_pipe", item)
            }

            withTimeout(8000L) {
                while (!libraryManager.isEpisodeWatched(mediaId, epKey)) {
                    delay(50)
                }
            }

            assertTrue(
                "Episode must be marked watched when crossing 95% completion threshold",
                libraryManager.isEpisodeWatched(mediaId, epKey)
            )
            assertEquals(
                "Library item status should be COMPLETED",
                DesktopWatchStatus.COMPLETED,
                libraryManager.getItem(mediaId)?.status
            )

            mockTransport.simulateEof()
            sessionJob.join()
            responderJob.cancel()
            testScope.cancel()
        } finally {
            tempFile.delete()
            libFile.delete()
        }
    }

    @Test
    fun testFlushFinalPositionOnExit() = runBlocking {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        val libFile = File.createTempFile("cs_lib_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val libraryManager = DesktopLibraryManager(libFile)
            val mockTransport = MockMpvIpcTransport()
            val testScope = CoroutineScope(Dispatchers.IO)

            val manager = ExternalPlayerManager(
                preferenceStore = store,
                libraryManager = libraryManager,
                transportFactory = { mockTransport }
            )

            val mediaId = "provider:https://example.com/flush_test"
            libraryManager.setStatus(
                DesktopLibraryItem(
                    id = mediaId,
                    title = "Flush Test",
                    url = "https://example.com/flush_test",
                    apiName = "provider",
                    status = DesktopWatchStatus.WATCHING
                ),
                DesktopWatchStatus.WATCHING
            )

            val item = MediaItem(
                url = "https://example.com/stream.mp4",
                title = "Flush Test",
                mediaId = mediaId,
                episodeKey = "s1e1",
                apiName = "provider"
            )

            var pollCount = 0
            val responderJob = testScope.launch {
                try {
                    while (isActive) {
                        val line = mockTransport.awaitSentLine(timeoutMillis = 500L) ?: continue
                        val reqId = Regex(""""request_id"\s*:\s*(\d+)""").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 1L
                        val response = when {
                            line.contains("\"time-pos\"") -> {
                                pollCount++
                                val pos = if (pollCount == 1) 30.0 else 35.0
                                """{"data": $pos, "request_id": $reqId, "error": "success"}"""
                            }
                            line.contains("\"duration\"") -> """{"data": 100.0, "request_id": $reqId, "error": "success"}"""
                            line.contains("\"pause\"") -> """{"data": false, "request_id": $reqId, "error": "success"}"""
                            line.contains("\"eof-reached\"") -> """{"data": false, "request_id": $reqId, "error": "success"}"""
                            else -> """{"data": null, "request_id": $reqId, "error": "success"}"""
                        }
                        mockTransport.simulateServerResponse(response)
                    }
                } catch (_: Throwable) {}
            }

            val sessionJob = testScope.launch {
                manager.startIpcSession(manager.currentSessionId, "mock_pipe", item)
            }

            // Wait for first poll (30s)
            withTimeout(15000L) {
                while (libraryManager.getItem(mediaId)?.progress?.positionMillis != 30000L) {
                    delay(50)
                }
            }

            // Wait for pollCount to reach 2 (at 35s, within the 10s throttling interval, so not saved by interval)
            withTimeout(15000L) {
                while (pollCount < 2) {
                    delay(50)
                }
            }

            // Disconnect transport to trigger exit flush
            mockTransport.simulateEof()
            sessionJob.join()

            // Verify final position (35s) was flushed on exit
            val finalItem = libraryManager.getItem(mediaId)
            assertEquals(35000L, finalItem?.progress?.positionMillis)

            responderJob.cancel()
            testScope.cancel()
        } finally {
            tempFile.delete()
            libFile.delete()
        }
    }

    @Test
    fun testRepeatedPlaybackSessionsIsolation() = runBlocking {
        val tempFile = File.createTempFile("cs_pref_test_", ".json")
        val libFile = File.createTempFile("cs_lib_test_", ".json")
        try {
            val store = JsonPreferenceStore(tempFile)
            val libraryManager = DesktopLibraryManager(libFile)
            val manager = ExternalPlayerManager(
                preferenceStore = store,
                libraryManager = libraryManager
            )

            val initialSession = manager.currentSessionId
            manager.stop()
            val afterStop = manager.currentSessionId
            assertTrue("Stop must increment session counter to invalidate stale sessions", afterStop > initialSession)

            manager.stop()
            val afterSecondStop = manager.currentSessionId
            assertTrue(afterSecondStop > afterStop)
        } finally {
            tempFile.delete()
            libFile.delete()
        }
    }
}
