// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.window

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DesktopLifecycleRegressionTest {

    @Test
    fun testLockReacquisitionAfterSimulatedAbruptTermination() {
        val tempLock = File.createTempFile("cs_abrupt_test_", ".lock")
        try {
            // Simulate instance 1 writing PID and terminating without clean release()
            tempLock.writeText("99999\n", Charsets.UTF_8)
            assertTrue("Stale lock file should exist on disk", tempLock.exists())

            // Fresh instance should cleanly acquire the lock despite leftover file
            val freshLock = DesktopSingleInstanceLock(tempLock)
            val acquired = freshLock.tryAcquire()
            assertTrue("Fresh instance must successfully acquire lock after prior abrupt termination", acquired)
            assertTrue("Fresh instance must hold lock", freshLock.isHoldingLock())

            // Lock content should be overwritten with current process PID
            val recordedPid = freshLock.getLockHolderPid()
            assertNotNull("PID must be recorded", recordedPid)
            assertEquals("PID must match current process", ProcessHandle.current().pid(), recordedPid)

            freshLock.release()
            assertFalse("Lock must be marked released", freshLock.isHoldingLock())
        } finally {
            if (tempLock.exists()) {
                tempLock.delete()
            }
        }
    }

    @Test
    fun testRepeatedRapidAcquisitionCycles() {
        val tempLock = File.createTempFile("cs_rapid_test_", ".lock")
        try {
            for (i in 1..20) {
                val lock = DesktopSingleInstanceLock(tempLock)
                assertTrue("Cycle $i acquisition must succeed", lock.tryAcquire())
                assertTrue("Cycle $i must report holding lock", lock.isHoldingLock())
                lock.release()
                assertFalse("Cycle $i must report released", lock.isHoldingLock())
            }
        } finally {
            if (tempLock.exists()) {
                tempLock.delete()
            }
        }
    }
}
