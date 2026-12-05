// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.window

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class DesktopLifecycleTest {

    @Test
    fun testSingleInstanceLockAcquisitionAndRelease() {
        val tempLockFile = File.createTempFile("cs_instance_test_", ".lock")
        try {
            val lock1 = DesktopSingleInstanceLock(tempLockFile)
            val lock2 = DesktopSingleInstanceLock(tempLockFile)

            // Primary instance acquires lock
            val acquired1 = lock1.tryAcquire()
            assertTrue("Primary lock must be acquired", acquired1)
            assertTrue("Primary lock must report holding lock", lock1.isHoldingLock())

            // Secondary instance attempts to acquire same lock
            val acquired2 = lock2.tryAcquire()
            assertFalse("Secondary lock must fail acquisition while primary holds it", acquired2)
            assertFalse("Secondary lock must not report holding lock", lock2.isHoldingLock())

            // Lock holder PID should match current process
            val holderPid = lock2.getLockHolderPid()
            assertNotNull("Holder PID should be recorded in lock file", holderPid)
            assertEquals("Holder PID should match current process", ProcessHandle.current().pid(), holderPid)

            // Release primary lock
            lock1.release()
            assertFalse("Primary lock must not hold lock after release", lock1.isHoldingLock())

            // Now secondary should be able to acquire
            val acquiredAfterRelease = lock2.tryAcquire()
            assertTrue("Secondary lock should acquire once primary has released", acquiredAfterRelease)
            lock2.release()
        } finally {
            if (tempLockFile.exists()) {
                tempLockFile.delete()
            }
        }
    }

    @Test
    fun testShutdownCoordinatorExecutionAndIdempotence() {
        DesktopShutdownCoordinator.clearHooks()

        val hook1Executed = AtomicBoolean(false)
        val hook2Executed = AtomicBoolean(false)
        val executionCounter = AtomicInteger(0)

        DesktopShutdownCoordinator.registerHook("Hook1") {
            hook1Executed.set(true)
            executionCounter.incrementAndGet()
        }
        DesktopShutdownCoordinator.registerHook("Hook2") {
            hook2Executed.set(true)
            executionCounter.incrementAndGet()
        }

        assertFalse("Shutdown should not be active initially", DesktopShutdownCoordinator.isShuttingDown)

        // Initiate shutdown first time
        DesktopShutdownCoordinator.initiateShutdown("UnitTest-1")
        assertTrue("Shutdown must be marked active", DesktopShutdownCoordinator.isShuttingDown)
        assertTrue("Hook1 must have executed", hook1Executed.get())
        assertTrue("Hook2 must have executed", hook2Executed.get())
        assertEquals("Each hook should execute exactly once", 2, executionCounter.get())

        // Initiate shutdown second time (idempotence verification)
        DesktopShutdownCoordinator.initiateShutdown("UnitTest-2")
        assertEquals("Subsequent calls to initiateShutdown must be no-ops", 2, executionCounter.get())

        DesktopShutdownCoordinator.clearHooks()
    }

    @Test
    fun testShutdownCoordinatorHandlesFaultyHooksGracefully() {
        DesktopShutdownCoordinator.clearHooks()

        val goodHookExecuted = AtomicBoolean(false)

        DesktopShutdownCoordinator.registerHook("FailingHook") {
            throw RuntimeException("Simulated catastrophic failure in shutdown hook")
        }
        DesktopShutdownCoordinator.registerHook("SurvivingHook") {
            goodHookExecuted.set(true)
        }

        // Must not throw or crash the caller
        DesktopShutdownCoordinator.initiateShutdown("UnitTest-ExceptionHandling")
        assertTrue("Subsequent hooks must execute even if earlier hook threw exception", goodHookExecuted.get())

        DesktopShutdownCoordinator.clearHooks()
    }
}
