// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.player.ipc

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MpvIpcClientTest {

    private lateinit var transport: MockMpvIpcTransport
    private lateinit var client: MpvIpcClient

    @Before
    fun setUp() {
        transport = MockMpvIpcTransport()
        client = MpvIpcClient(transport = transport)
    }

    @After
    fun tearDown() {
        client.close()
    }

    @Test
    fun testCommandSerializationAndSuccessfulResponse() = runBlocking {
        val started = client.start("pipe_test")
        assertTrue("Client should connect successfully", started)
        assertEquals(MpvIpcConnectionState.CONNECTED, client.state.value)

        val deferredResponse = async(Dispatchers.IO) {
            client.sendCommand(listOf("get_property", "time-pos"))
        }

        val sentLine = transport.awaitSentLine()
        assertNotNull("Client should send command", sentLine)
        assertTrue("Sent line must contain get_property", sentLine!!.contains("get_property"))
        assertTrue("Sent line must contain time-pos", sentLine.contains("time-pos"))
        assertTrue("Sent line must contain request_id", sentLine.contains("request_id"))

        // Simulate MPV response
        transport.simulateServerResponse("""{"data": 124.5, "request_id": 1, "error": "success"}""")

        val response = withTimeout(2000L) { deferredResponse.await() }
        assertTrue("Response must indicate success", response.isSuccess)
        assertEquals(1L, response.requestId)
        assertNotNull("Response data must not be null", response.data)
    }

    @Test
    fun testRequestResponseCorrelationOutOfOrder() = runBlocking {
        client.start("pipe_test")

        val req1 = async(Dispatchers.IO) { client.sendCommand(listOf("get_property", "time-pos")) }
        val sent1 = transport.awaitSentLine()
        assertNotNull(sent1)

        val req2 = async(Dispatchers.IO) { client.sendCommand(listOf("get_property", "duration")) }
        val sent2 = transport.awaitSentLine()
        assertNotNull(sent2)

        // Reply to req2 first (ID 2), then req1 (ID 1)
        transport.simulateServerResponse("""{"data": 3600.0, "request_id": 2, "error": "success"}""")
        transport.simulateServerResponse("""{"data": 120.0, "request_id": 1, "error": "success"}""")

        val res1 = req1.await()
        val res2 = req2.await()

        assertEquals(1L, res1.requestId)
        assertEquals(2L, res2.requestId)
        assertTrue(res1.isSuccess)
        assertTrue(res2.isSuccess)
    }

    @Test
    fun testPropertyUnavailableReturnsNullWithoutThrowing() = runBlocking {
        client.start("pipe_test")

        val queryJob = async(Dispatchers.IO) {
            client.queryTimePos()
        }

        transport.awaitSentLine()
        transport.simulateServerResponse("""{"error": "property unavailable", "request_id": 1}""")

        val result = queryJob.await()
        assertNull("Unavailable property must return null without throwing", result)
    }

    @Test
    fun testMalformedJsonLinesDoNotCrashReader() = runBlocking {
        client.start("pipe_test")

        val queryJob = async(Dispatchers.IO) {
            client.sendCommand(listOf("get_property", "pause"))
        }

        transport.awaitSentLine()

        // Send corrupt/malformed lines
        transport.simulateServerResponse("INVALID_JSON_DATA_HERE")
        transport.simulateServerResponse("{corrupt: true, unclosed")
        transport.simulateServerResponse("")

        // Followed by valid response
        transport.simulateServerResponse("""{"data": true, "request_id": 1, "error": "success"}""")

        val response = withTimeout(2000L) { queryJob.await() }
        assertTrue(response.isSuccess)
        assertEquals(MpvIpcConnectionState.CONNECTED, client.state.value)
    }

    @Test
    fun testUnsolicitedEventsParsing() = runBlocking {
        client.start("pipe_test")

        transport.simulateServerEvent("""{"event": "pause"}""")
        withTimeout(2000L) {
            while (client.lastEvent.value?.event != "pause") {
                delay(10)
            }
        }
        assertEquals("pause", client.lastEvent.value?.event)

        transport.simulateServerEvent("""{"event": "property-change", "name": "volume", "data": 80.0, "id": 5}""")
        withTimeout(2000L) {
            while (client.lastEvent.value?.event != "property-change") {
                delay(10)
            }
        }
        assertEquals("property-change", client.lastEvent.value?.event)
        assertEquals("volume", client.lastEvent.value?.name)
    }

    @Test
    fun testEndOfFileEofTriggersCompletedProgress() = runBlocking {
        client.start("pipe_test")

        // Seed initial progress with duration 1000s, position 800s
        val progressField = client.javaClass.getDeclaredField("_progress").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val stateFlow = progressField.get(client) as kotlinx.coroutines.flow.MutableStateFlow<MpvPlaybackProgress?>
        stateFlow.value = MpvPlaybackProgress(positionSeconds = 800.0, durationSeconds = 1000.0)

        // MPV sends end-file with reason eof
        transport.simulateServerEvent("""{"event": "end-file", "reason": "eof"}""")
        withTimeout(2000L) {
            while (client.progress.value?.positionSeconds != 1000.0) {
                delay(10)
            }
        }

        val updated = client.progress.value
        assertNotNull(updated)
        assertEquals(1000.0, updated!!.positionSeconds!!, 0.001)
        assertEquals(1000.0, updated.durationSeconds!!, 0.001)
        assertTrue("Should be effectively completed", updated.isEffectivelyCompleted())
    }

    @Test
    fun testEndOfFileErrorDoesNotForceComplete() = runBlocking {
        client.start("pipe_test")

        val progressField = client.javaClass.getDeclaredField("_progress").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val stateFlow = progressField.get(client) as kotlinx.coroutines.flow.MutableStateFlow<MpvPlaybackProgress?>
        stateFlow.value = MpvPlaybackProgress(positionSeconds = 500.0, durationSeconds = 1000.0)

        transport.simulateServerEvent("""{"event": "end-file", "reason": "error"}""")
        withTimeout(2000L) {
            while (client.lastEvent.value?.event != "end-file") {
                delay(10)
            }
        }

        val current = client.progress.value
        assertEquals(500.0, current!!.positionSeconds!!, 0.001)
        assertFalse("Playback should not be marked completed on error", current.isEffectivelyCompleted())
    }

    @Test
    fun testPollPlaybackProgressWithZeroOverwriteProtection() = runBlocking {
        client.start("pipe_test")

        // 1. Initial poll returning 150.0s / 300.0s
        val pollJob1 = async(Dispatchers.IO) { client.pollPlaybackProgress() }
        transport.awaitSentLine() // time-pos
        transport.simulateServerResponse("""{"data": 150.0, "request_id": 1, "error": "success"}""")
        transport.awaitSentLine() // duration
        transport.simulateServerResponse("""{"data": 300.0, "request_id": 2, "error": "success"}""")
        transport.awaitSentLine() // pause
        transport.simulateServerResponse("""{"data": false, "request_id": 3, "error": "success"}""")

        val result1 = pollJob1.await()
        assertNotNull(result1)
        assertEquals(150000L, result1!!.toPositionMillis())
        assertEquals(300000L, result1.toDurationMillis())
        assertEquals(0.5f, result1.calculateProgressRatio()!!, 0.001f)

        // 2. Second poll returning 0.0s (startup/buffering anomaly while previous progress was 150s)
        val pollJob2 = async(Dispatchers.IO) { client.pollPlaybackProgress() }
        transport.awaitSentLine() // time-pos
        transport.simulateServerResponse("""{"data": 0.0, "request_id": 4, "error": "success"}""")
        transport.awaitSentLine() // duration
        transport.simulateServerResponse("""{"data": 300.0, "request_id": 5, "error": "success"}""")
        transport.awaitSentLine() // pause
        transport.simulateServerResponse("""{"data": false, "request_id": 6, "error": "success"}""")

        val result2 = pollJob2.await()
        assertNotNull(result2)
        assertEquals("Zero-overwrite guard must preserve 150s progress", 150000L, result2!!.toPositionMillis())
    }

    @Test
    fun testInvalidTimeValuesHandling() {
        val negativePos = MpvPlaybackProgress(positionSeconds = -5.0, durationSeconds = 100.0)
        assertFalse(negativePos.isValid())
        assertNull(negativePos.toPositionMillis())
        assertNull(negativePos.calculateProgressRatio())

        val zeroDuration = MpvPlaybackProgress(positionSeconds = 10.0, durationSeconds = 0.0)
        assertFalse(zeroDuration.isValid())
        assertNull(zeroDuration.toDurationMillis())
        assertNull(zeroDuration.calculateProgressRatio())

        val nanDuration = MpvPlaybackProgress(positionSeconds = 10.0, durationSeconds = Double.NaN)
        assertFalse(nanDuration.isValid())
        assertNull(nanDuration.calculateProgressRatio())

        val almostDone = MpvPlaybackProgress(positionSeconds = 95.0, durationSeconds = 100.0)
        assertTrue(almostDone.isValid())
        assertEquals(0.95f, almostDone.calculateProgressRatio()!!, 0.001f)
        assertTrue("95% must be effectively completed", almostDone.isEffectivelyCompleted(0.95f))

        val inProgress = MpvPlaybackProgress(positionSeconds = 94.0, durationSeconds = 100.0)
        assertFalse("94% is below 95% completion threshold", inProgress.isEffectivelyCompleted(0.95f))
    }

    @Test
    fun testDisconnectionAndEofHandling() = runBlocking {
        client.start("pipe_test")
        assertEquals(MpvIpcConnectionState.CONNECTED, client.state.value)

        val pendingJob = async(Dispatchers.IO) {
            client.sendCommand(listOf("get_property", "time-pos"))
        }

        transport.awaitSentLine()
        // Simulate MPV closing the pipe
        transport.simulateEof()

        val response = withTimeout(2000L) { pendingJob.await() }
        assertFalse("Pending request must fail upon EOF", response.isSuccess)
        assertEquals(MpvIpcConnectionState.DISCONNECTED, client.state.value)
    }

    @Test
    fun testCancellationAndTeardown() = runBlocking {
        client.start("pipe_test")
        assertEquals(MpvIpcConnectionState.CONNECTED, client.state.value)

        val pendingJob = async(Dispatchers.IO) {
            client.sendCommand(listOf("get_property", "time-pos"), timeoutMillis = 10_000L)
        }

        transport.awaitSentLine()
        client.stop()

        assertEquals(MpvIpcConnectionState.DISCONNECTED, client.state.value)
        assertFalse("Transport must be closed", transport.isConnected)

        val response = withTimeout(2000L) { pendingJob.await() }
        assertFalse("Request must fail on client stop", response.isSuccess)
    }

    @Test
    fun testMockTransportConnectionFailure() = runBlocking {
        transport.shouldConnectSucceed = false
        val started = client.start("non_existent_pipe")
        assertFalse("Connection must fail if transport rejects", started)
        assertEquals(MpvIpcConnectionState.ERROR, client.state.value)
    }
}
