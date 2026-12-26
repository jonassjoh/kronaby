package io.github.jonassjoh.kronaby.android.diagnostics

import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DiagnosticLogTest {
    private val directory = Files.createTempDirectory("diagnostic-log").toFile()
    private val file = File(directory, "log.txt")
    private val direct = Executor { it.run() }
    private var time = Instant.parse("2026-12-19T10:00:00Z")
    private var settings = DiagnosticLogSettings()

    private fun newLog() = DiagnosticLog(file, { settings }, { time }, direct)

    @Test
    fun shortLogKeepsTheLastLinesInMemoryOnly() {
        val log = newLog()
        repeat(DiagnosticLog.SHORT_LINE_LIMIT + 5) { log.add("line $it") }

        val lines = log.snapshot()
        assertEquals(DiagnosticLog.SHORT_LINE_LIMIT, lines.size)
        assertTrue(lines.first().endsWith("line 5"))
        assertFalse(file.exists())
    }

    @Test
    fun dayLogDropsLinesOlderThanADayAndOutlastsARestart() {
        settings = DiagnosticLogSettings(keepDay = true)
        val log = newLog()
        log.add("old")
        time = time.plus(Duration.ofHours(23))
        log.add("crash\n  at somewhere")
        time = time.plus(Duration.ofHours(2))
        log.add("new")

        assertEquals(2, log.snapshot().size)
        val restarted = newLog().snapshot()
        assertEquals(2, restarted.size)
        assertTrue(restarted.first().endsWith("crash\n  at somewhere"))
        assertTrue(restarted.last().endsWith("new"))
    }

    @Test
    fun switchingSavesTheLinesHeldAndSwitchingBackRemovesTheFile() {
        val log = newLog()
        log.add("before")
        settings = DiagnosticLogSettings(keepDay = true)
        log.settingsChanged()
        log.add("after")
        assertEquals(2, file.readLines().size)

        settings = DiagnosticLogSettings()
        log.settingsChanged()
        assertFalse(file.exists())
        assertEquals(2, log.snapshot().size)
    }

    @Test
    fun aStartWithTheShortLogRemovesAnOlderFile() {
        file.writeText("$time left over\n")
        assertTrue(newLog().snapshot().isEmpty())
        assertFalse(file.exists())
    }

    @Test
    fun withoutWatchTrafficCommandsAndEventsAreLeftOut() {
        settings = DiagnosticLogSettings(watchTraffic = false)
        val log = newLog()

        assertFalse(log.add("TX vibrator_start: 0a"))
        assertFalse(log.add("RX event: 01"))
        assertFalse(log.add("Event: Button(1)"))
        assertTrue(log.add("Disconnected: link lost"))
        assertEquals(1, log.snapshot().size)
    }

    @Test
    fun theSavedFileIsRewrittenOnceDroppedLinesPileUp() {
        settings = DiagnosticLogSettings(keepDay = true)
        val log = newLog()
        repeat(600) { log.add("early $it") }
        time = time.plus(Duration.ofHours(25))
        repeat(600) { log.add("late $it") }

        assertEquals(600, log.snapshot().size)
        assertTrue(file.readLines().size < 1200)
    }

    @Test
    fun aFewLinesADayStillLeaveTheFileWithinADay() {
        settings = DiagnosticLogSettings(keepDay = true)
        val log = newLog()
        log.add("first")
        repeat(30) {
            time = time.plus(Duration.ofHours(1))
            log.add("hour $it")
        }

        assertFalse(file.readLines().any { it.endsWith("first") })
        assertFalse(file.readLines().any { it.endsWith("hour 0") })
        assertTrue(file.readLines().last().endsWith("hour 29"))
    }

    @Test
    fun aClosedLogRemovesItsFileAndKeepsNothingMore() {
        settings = DiagnosticLogSettings(keepDay = true)
        val log = newLog()
        log.add("before")
        File(file.path + ".new").writeText("draft")
        log.close()

        assertFalse(file.exists())
        assertFalse(File(file.path + ".new").exists())
        assertFalse(log.add("after"))
        assertFalse(file.exists())
        assertTrue(log.snapshot().isEmpty())
    }

    @Test
    fun aClosedLogDoesNotWriteItsFileAgainWhenTheSettingsChange() {
        settings = DiagnosticLogSettings(keepDay = true)
        val log = newLog()
        log.add("before")
        log.close()
        settings = DiagnosticLogSettings()
        log.settingsChanged()
        file.writeText("a new slot's line\n")
        settings = DiagnosticLogSettings(keepDay = true)
        log.settingsChanged()

        assertEquals(listOf("a new slot's line"), file.readLines())
    }

    @Test
    fun logsOfRemovedSlotsAreRemovedAndOthersKept() {
        val kept = listOf(DiagnosticLog.slotFile(directory, 0), DiagnosticLog.slotFile(directory, 2))
        val gone = listOf(
            DiagnosticLog.slotFile(directory, 1),
            File(DiagnosticLog.slotFile(directory, 1).path + ".new"),
            DiagnosticLog.slotFile(directory, 3),
        )
        val other = File(directory, "last-crash.txt")
        (kept + gone + other).forEach { it.writeText("x") }

        DiagnosticLog.removeOrphans(directory, setOf(0, 2))

        kept.forEach { assertTrue(it.exists(), it.name) }
        gone.forEach { assertFalse(it.exists(), it.name) }
        assertTrue(other.exists())
    }

    @Test
    fun sharedCopiesGoOnceTheyAreOld() {
        val shared = File(directory, "shared").apply { mkdirs() }
        val old = File(shared, "old.txt").apply { writeText("x") }
        val fresh = File(shared, "fresh.txt").apply { writeText("x") }
        val now = 10_000_000L
        old.setLastModified(now - Duration.ofHours(2).toMillis())
        fresh.setLastModified(now - Duration.ofMinutes(5).toMillis())

        DiagnosticLog.removeSharedCopies(shared, now, Duration.ofHours(1))

        assertFalse(old.exists())
        assertTrue(fresh.exists())
    }

    @Test
    fun closingEndsTheWriterAfterTheLinesStillWaiting() {
        settings = DiagnosticLogSettings(keepDay = true)
        val writer = Executors.newSingleThreadExecutor()
        val log = DiagnosticLog(file, { settings }, { time }, writer)
        repeat(50) { log.add("line $it") }

        log.close()
        assertTrue(writer.awaitTermination(5, TimeUnit.SECONDS))
        assertFalse(file.exists())
        // A late line from the removed slot is dropped instead of reaching the ended writer.
        assertFalse(log.add("late"))
    }

    @Test
    fun aLogClosedWhileTheSavedDayIsReadKeepsNothing() {
        settings = DiagnosticLogSettings(keepDay = true)
        newLog().add("saved")
        val pending = ArrayDeque<Runnable>()
        val log = DiagnosticLog(file, { settings }, { time }, Executor { pending.addLast(it) })

        log.close()
        while (pending.isNotEmpty()) pending.removeFirst().run()

        assertFalse(file.exists())
        assertTrue(log.snapshot().isEmpty())
    }

    @Test
    fun aLogClosedWhileTheSavedDayIsReadGivesItsEndedWriterNoTask() {
        settings = DiagnosticLogSettings(keepDay = true)
        newLog().add("saved")
        val fileReadable = CountDownLatch(1)
        val failures = java.util.concurrent.atomic.AtomicInteger()
        val writer = Executors.newSingleThreadExecutor { task ->
            Thread(task).apply { setUncaughtExceptionHandler { _, _ -> failures.incrementAndGet() } }
        }
        writer.execute { fileReadable.await() }
        val log = DiagnosticLog(file, { settings }, { time }, writer)

        log.close()
        fileReadable.countDown()
        assertTrue(writer.awaitTermination(5, TimeUnit.SECONDS))

        assertEquals(0, failures.get())
        assertFalse(file.exists())
    }

    @Test
    fun linesLoggedWhileTheSavedDayIsReadComeAfterIt() {
        settings = DiagnosticLogSettings(keepDay = true)
        newLog().add("saved")
        val pending = ArrayDeque<Runnable>()
        val log = DiagnosticLog(file, { settings }, { time }, Executor { pending.addLast(it) })
        time = time.plusSeconds(1)
        log.add("early")
        assertEquals(1, file.readLines().size)
        while (pending.isNotEmpty()) pending.removeFirst().run()
        time = time.plusSeconds(1)
        log.add("late")
        while (pending.isNotEmpty()) pending.removeFirst().run()

        val lines = log.snapshot()
        assertEquals(listOf("saved", "early", "late"), lines.map { it.substringAfter(' ') })
        assertEquals(lines, file.readLines())
    }

    @Test
    fun switchingToTheShortLogWhileTheSavedDayIsReadRemovesTheFile() {
        settings = DiagnosticLogSettings(keepDay = true)
        newLog().add("saved")
        val pending = ArrayDeque<Runnable>()
        val log = DiagnosticLog(file, { settings }, { time }, Executor { pending.addLast(it) })
        settings = DiagnosticLogSettings()
        log.settingsChanged()
        log.add("early")
        while (pending.isNotEmpty()) pending.removeFirst().run()

        assertFalse(file.exists())
        assertEquals(listOf("saved", "early"), log.snapshot().map { it.substringAfter(' ') })
    }

    @Test
    fun aSnapshotWaitsForTheSavedDay() {
        settings = DiagnosticLogSettings(keepDay = true)
        newLog().add("saved")
        val fileReadable = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val log = DiagnosticLog(file, { settings }, { time }) { task ->
                worker.execute {
                    fileReadable.await()
                    task.run()
                }
            }
            log.add("early")
            thread {
                Thread.sleep(100)
                fileReadable.countDown()
            }

            assertEquals(listOf("saved", "early"), log.snapshot().map { it.substringAfter(' ') })
        } finally {
            fileReadable.countDown()
            worker.shutdown()
        }
    }
}
