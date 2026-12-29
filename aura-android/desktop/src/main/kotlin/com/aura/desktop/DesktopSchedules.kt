package com.aura.desktop

import com.aura.aura_ui.AuraLog
import com.aura.aura_ui.agentcore.JobRunner
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Runs the due schedules once a minute, then [upkeep], for as long as the caller's coroutine lives.
 *
 * - Contract: only one running AURA on [root] does it: the one that holds `schedules.lock`. Another
 *   takes over within a minute after that one closes. A job that came due while AURA was closed runs at
 *   the next start.
 * - Fails: a job that throws is logged and tried again at its next time.
 */
suspend fun runSchedules(root: File, jobs: JobRunner, upkeep: suspend () -> Unit = {}) = withContext(Dispatchers.IO) {
    RandomAccessFile(File(root, "schedules.lock"), "rw").use { file ->
        while (file.channel.tryLock() == null) delay(EVERY_MS)
        while (isActive) {
            try {
                jobs.runDue()
                upkeep()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AuraLog.w("Schedules", "a pass failed", e)
            }
            delay(EVERY_MS)
        }
    }
}

private const val EVERY_MS = 60_000L
