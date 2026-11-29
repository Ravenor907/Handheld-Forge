package io.github.ravenor907.handheldforge.core

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Regression (owner, 2026-11-28): after a Ventoy install, Add images couldn't read the drive until
 * it was unplugged and plugged back in, because the drive list opened the same drive at the same time.
 */
class DriveGateTest {
    @Test
    fun aSecondUserWaitsForTheFirst() {
        val gate = DriveGate()
        val first = gate.enter("/dev/bus/usb/001/004", 0)
        assertNotNull(first)
        assertNull("the drive list must skip a drive another step is reading", gate.enter("/dev/bus/usb/001/004", 0))
        first!!.close()
        val again = gate.enter("/dev/bus/usb/001/004", 0)
        assertNotNull("free again once the first user is done", again)
        again!!.close()
    }

    @Test
    fun aWaitingUserGetsTheDriveWhenItIsFreed() {
        val gate = DriveGate()
        val first = gate.enter("a", 0)!!
        val waiting = CountDownLatch(1)
        var got: DriveGate.Pass? = null
        val t = thread {
            waiting.countDown()
            got = gate.enter("a", 10_000)
        }
        assertTrue(waiting.await(5, TimeUnit.SECONDS))
        Thread.sleep(100)
        first.close()
        t.join(10_000)
        assertNotNull(got)
        got!!.close()
    }

    @Test
    fun closingTwiceFreesOnlyOnce() {
        val gate = DriveGate()
        val first = gate.enter("a", 0)!!
        first.close()
        first.close()
        val second = gate.enter("a", 0)
        assertNotNull(second)
        assertNull("a second close of an old pass must not open the drive to a third user", gate.enter("a", 0))
        second!!.close()
    }

    @Test
    fun differentDrivesDontWaitForEachOther() {
        val gate = DriveGate()
        val a = gate.enter("a", 0)!!
        val b = gate.enter("b", 0)
        assertNotNull(b)
        a.close()
        b!!.close()
    }
}
