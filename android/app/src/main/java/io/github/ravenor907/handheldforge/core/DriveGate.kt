package io.github.ravenor907.handheldforge.core

import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lets one part of the app use a drive at a time. Two USB connections to the same drive take it
 * from each other (Android's forced claim drops the other connection's claim) and mix their SCSI
 * commands, so one of the reads fails. That happened right after a Ventoy install: Add images read
 * the drive while the drive list was looking at it again, the read failed, and the screen stayed
 * stuck until the drive was unplugged and plugged back in.
 */
class DriveGate {
    private val locks = ConcurrentHashMap<String, Semaphore>()

    /** Waits up to [waitMs] for the drive named [key]; null if something else still has it. Close the pass when done. */
    fun enter(key: String, waitMs: Long): Pass? {
        val lock = locks.computeIfAbsent(key) { Semaphore(1) }
        return if (lock.tryAcquire(waitMs, TimeUnit.MILLISECONDS)) Pass(lock) else null
    }

    /** Holds the drive until closed; closing again does nothing. */
    class Pass internal constructor(private val lock: Semaphore) : Closeable {
        private val open = AtomicBoolean(true)
        override fun close() {
            if (open.compareAndSet(true, false)) lock.release()
        }
    }

    companion object {
        /** The one gate for the whole app (screen and background jobs alike). */
        val shared = DriveGate()
    }
}
