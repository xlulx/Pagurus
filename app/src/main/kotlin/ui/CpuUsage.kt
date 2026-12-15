package io.github.xlulx.pagurus.ui

import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/**
 * CPU time of the app's threads and of the processes it started (Linux included), from /proc. Reads only names and
 * times: command lines can hold paths or secrets.
 */
object CpuUsage {
    /** CPU time in clock ticks; [childTicks]: of the children it has waited for. */
    data class Stat(val id: Int, val name: String, val ticks: Long, val childTicks: Long)

    class Sample(
        val atMs: Long,
        val threads: Map<Int, Stat>,
        val processes: Map<Int, Stat>,
        /** Of processes that have ended. */
        val finishedTicks: Long,
    )

    /** Threads or processes of one name; [recentTicks] between the two samples. */
    data class Row(val name: String, val count: Int, val totalTicks: Long, val recentTicks: Long)

    class Report(
        val ticksPerSecond: Long,
        val seconds: Double,
        val threads: List<Row>,
        val processes: List<Row>,
        val finishedTicks: Long,
        val runningMs: Long,
        val awakeMs: Long,
    )

    const val SAMPLE_MS = 3_000L

    /** The comm field can hold spaces and parentheses: it ends at the last ')'. */
    fun parseStat(line: String): Stat? {
        val open = line.indexOf('(')
        val close = line.lastIndexOf(')')
        if (open <= 0 || close < open) return null
        val id = line.substring(0, open).trim().toIntOrNull() ?: return null
        val fields = line.substring(close + 1).trim().split(' ')
        // After the name: state, ppid, ... utime is the 12th, then stime, cutime, cstime.
        if (fields.size < 15) return null
        val numbers = (11..14).map { fields[it].toLongOrNull() ?: return null }
        return Stat(id, line.substring(open + 1, close), numbers[0] + numbers[1], numbers[2] + numbers[3])
    }

    fun sample(
        proc: File = File("/proc"),
        self: Int = Process.myPid(),
        uid: Int = Os.getuid(),
        nowMs: Long = SystemClock.elapsedRealtime(),
        owner: (File) -> Int? = { runCatching { Os.stat(it.path).st_uid }.getOrNull() },
    ): Sample {
        val threads = File(proc, "$self/task").listFiles().orEmpty().mapNotNull { read(File(it, "stat")) }
        val processes = proc.listFiles().orEmpty()
            .filter { it.name.all(Char::isDigit) && it.name != self.toString() && owner(it) == uid }
            .mapNotNull { read(File(it, "stat")) }
        val app = read(File(proc, "$self/stat"))
        return Sample(
            nowMs,
            threads.associateBy { it.id },
            processes.associateBy { it.id },
            (app?.childTicks ?: 0) + processes.sumOf { it.childTicks },
        )
    }

    fun report(before: Sample, after: Sample, ticksPerSecond: Long, runningMs: Long, awakeMs: Long) = Report(
        ticksPerSecond,
        (after.atMs - before.atMs).coerceAtLeast(1) / 1000.0,
        rows(before.threads, after.threads),
        rows(before.processes, after.processes),
        after.finishedTicks,
        runningMs,
        awakeMs,
    )

    fun lines(report: Report, limit: Int): List<String> {
        val hz = report.ticksPerSecond
        fun row(r: Row) = "  " + (if (r.count > 1) "${r.name} ×${r.count}" else r.name).take(NAME).padEnd(NAME) +
            duration(r.totalTicks * 1000 / hz).padStart(TIME) +
            "${(r.recentTicks * 100.0 / hz / report.seconds).roundToInt()}%".padStart(SHARE)
        fun group(title: String, rows: List<Row>) =
            listOf("$title: ${duration(rows.sumOf { it.totalTicks } * 1000 / hz)}") +
                rows.take(limit).map(::row) +
                listOfNotNull("  … ${rows.size - limit} more".takeIf { rows.size > limit })
        return listOf(
            "app running: ${duration(report.runningMs)}, kept the phone awake: ${duration(report.awakeMs)}",
            "name".padEnd(NAME + 2) + "total".padStart(TIME) +
                "now".padStart(SHARE) + " (last ${report.seconds.roundToInt()} s)",
        ) + group("app", report.threads) + group("processes", report.processes) +
            "ended processes: ${duration(report.finishedTicks * 1000 / hz)}"
    }

    fun duration(ms: Long): String {
        val s = ms / 1000
        return when {
            s >= 3600 -> String.format(Locale.ROOT, "%dh %02dm", s / 3600, s / 60 % 60)
            s >= 60 -> String.format(Locale.ROOT, "%dm %02ds", s / 60, s % 60)
            else -> String.format(Locale.ROOT, "%.1fs", ms / 1000.0)
        }
    }

    /** Two samples [SAMPLE_MS] apart. */
    fun measure(awakeMs: () -> Long): Report {
        val before = sample()
        Thread.sleep(SAMPLE_MS)
        val after = sample()
        return report(
            before, after, Os.sysconf(OsConstants._SC_CLK_TCK),
            SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime(), awakeMs(),
        )
    }

    private fun rows(before: Map<Int, Stat>, after: Map<Int, Stat>): List<Row> =
        after.values.groupBy { it.name }.map { (name, stats) ->
            Row(name, stats.size, stats.sumOf { it.ticks }, stats.sumOf { it.ticks - (before[it.id]?.ticks ?: it.ticks) })
        }.sortedWith(compareByDescending<Row> { it.totalTicks }.thenBy { it.name })

    private fun read(file: File): Stat? = runCatching { parseStat(file.readText()) }.getOrNull()

    private const val NAME = 16
    private const val TIME = 8
    private const val SHARE = 5
}
