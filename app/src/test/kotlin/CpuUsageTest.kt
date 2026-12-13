package io.github.xlulx.pagurus

import io.github.xlulx.pagurus.ui.CpuUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CpuUsageTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun stat(id: Int, name: String, ticks: Long, childTicks: Long = 0) =
        "$id ($name) S 1 1 1 0 -1 0 0 0 0 0 $ticks 0 $childTicks 0 20 0 1 0 100 0 0"

    @Test
    fun `a name can hold spaces and parentheses`() {
        val parsed = CpuUsage.parseStat("42 (a (b) c) S 1 1 1 0 -1 0 0 0 0 0 7 3 5 2 20 0 1 0 100 0 0")

        assertEquals(CpuUsage.Stat(42, "a (b) c", ticks = 10, childTicks = 7), parsed)
    }

    @Test
    fun `broken lines are skipped`() {
        assertNull(CpuUsage.parseStat(""))
        assertNull(CpuUsage.parseStat("42 (short) S 1 2"))
        assertNull(CpuUsage.parseStat("x (name) S 1 1 1 0 -1 0 0 0 0 0 7 3 5 2 20"))
    }

    private fun proc(threads: Map<Int, String>, processes: Map<Int, String>, appChildTicks: Long = 0): File {
        val proc = tmp.newFolder()
        File(proc, "100").mkdirs()
        File(proc, "100/stat").writeText(stat(100, "app", 0, appChildTicks))
        threads.forEach { (id, line) -> File(proc, "100/task/$id").apply { mkdirs() }.resolve("stat").writeText(line) }
        processes.forEach { (id, line) -> File(proc, "$id").apply { mkdirs() }.resolve("stat").writeText(line) }
        File(proc, "self").mkdirs()
        return proc
    }

    @Test
    fun `a sample holds the app's threads, its user's other processes and what ended`() {
        val proc = proc(
            threads = mapOf(100 to stat(100, "main", 50), 101 to stat(101, "compositor", 30)),
            processes = mapOf(200 to stat(200, "proot", 5, childTicks = 40), 300 to stat(300, "other", 9)),
            appChildTicks = 7,
        )

        val sample = CpuUsage.sample(proc, self = 100, uid = 1, nowMs = 0) { if (it.name == "300") 2 else 1 }

        assertEquals(setOf("main", "compositor"), sample.threads.values.map { it.name }.toSet())
        assertEquals(listOf("proot"), sample.processes.values.map { it.name })
        assertEquals(47L, sample.finishedTicks)
    }

    @Test
    fun `rows join one name, sort by total and count recent time`() {
        val before = CpuUsage.Sample(
            0, mapOf(1 to CpuUsage.Stat(1, "compositor", 100, 0)),
            mapOf(10 to CpuUsage.Stat(10, "bash", 5, 0), 11 to CpuUsage.Stat(11, "bash", 5, 0)), 0,
        )
        val after = CpuUsage.Sample(
            2_000, mapOf(1 to CpuUsage.Stat(1, "compositor", 300, 0)),
            mapOf(
                10 to CpuUsage.Stat(10, "bash", 6, 0), 11 to CpuUsage.Stat(11, "bash", 5, 0),
                12 to CpuUsage.Stat(12, "labwc", 50, 0),
            ),
            25,
        )

        val report = CpuUsage.report(before, after, ticksPerSecond = 100, runningMs = 3_600_000, awakeMs = 61_000)

        assertEquals(listOf(CpuUsage.Row("compositor", 1, 300, 200)), report.threads)
        assertEquals(listOf(CpuUsage.Row("labwc", 1, 50, 0), CpuUsage.Row("bash", 2, 11, 1)), report.processes)
        val lines = CpuUsage.lines(report, limit = 1)
        assertEquals("app running: 1h 00m, kept the phone awake: 1m 01s", lines[0])
        assertTrue(lines.any { it.startsWith("  compositor") && it.endsWith("3.0s 100%") })
        assertTrue(lines.contains("  … 1 more"))
        assertEquals("ended processes: 0.3s", lines.last())
    }

    @Test
    fun `durations`() {
        assertEquals("0.5s", CpuUsage.duration(500))
        assertEquals("2m 05s", CpuUsage.duration(125_000))
        assertEquals("2h 49m", CpuUsage.duration((2 * 3600 + 49 * 60 + 29) * 1000L))
    }

    @Test
    fun `awake time adds up the held spans`() {
        val awake = AwakeTime()
        awake.held(true, nowMs = 1_000)
        awake.held(true, nowMs = 2_000)
        assertEquals(3_000, awake.ms(nowMs = 4_000))
        awake.held(false, nowMs = 5_000)
        awake.held(false, nowMs = 6_000)
        awake.held(true, nowMs = 10_000)
        assertEquals(5_000, awake.ms(nowMs = 11_000))
    }
}
