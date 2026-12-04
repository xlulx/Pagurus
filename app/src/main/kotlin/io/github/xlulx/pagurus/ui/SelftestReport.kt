package io.github.xlulx.pagurus.ui

/**
 * What Settings shows after "Run test" ran `pagurus-selftest`: its first line (backend, rootfs, app), then
 * "All checks passed." or only the checks that failed, with their output.
 */
internal object SelftestReport {
    const val COMMAND = "/usr/local/bin/pagurus-selftest"
    const val TIMEOUT_SECONDS = 180L

    /** [exit] is null when the test did not finish in [TIMEOUT_SECONDS]. */
    fun summary(output: String, exit: Int?): String {
        val lines = output.lines()
        val header = lines.firstOrNull { it.startsWith(HEADER) }
        val failures = mutableListOf<String>()
        var inFailure = false
        for (line in lines) {
            inFailure = line.startsWith(FAIL) || (inFailure && line.startsWith(DETAIL))
            if (inFailure) failures += line
        }
        val result = when {
            exit == 0 -> listOf(ALL_PASSED)
            exit == null -> failures + "The test did not finish in $TIMEOUT_SECONDS s."
            failures.isNotEmpty() -> failures
            // Not a failed check (e.g. the script is missing): all of it.
            else -> return "${output.trimEnd()}\n[exit: $exit]".trimStart()
        }
        return (listOfNotNull(header) + result).joinToString("\n")
    }

    const val ALL_PASSED = "All checks passed."
    private const val HEADER = "Pagurus self-test:"
    private const val FAIL = "FAIL  "
    private const val DETAIL = "      "
}
