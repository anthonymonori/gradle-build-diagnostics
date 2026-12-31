package me.monori.gradle.builddiagnostics.parser

import me.monori.gradle.builddiagnostics.core.Attribution
import me.monori.gradle.builddiagnostics.core.Category
import me.monori.gradle.builddiagnostics.core.DiagnosticDraft
import me.monori.gradle.builddiagnostics.core.Origin
import me.monori.gradle.builddiagnostics.core.Severity
import me.monori.gradle.builddiagnostics.core.SourceLocation
import java.net.URI

internal class StatefulOutputParser(
    private val origin: Origin,
    private val contextLinesBefore: Int = 0,
    private val contextLinesAfter: Int = 3,
    private val customErrorMatchers: List<Regex> = emptyList(),
    private val customWarningMatchers: List<Regex> = emptyList(),
) {
    private val remainder = StringBuilder()
    private val preceding = ArrayDeque<String>()
    private var pending: Pending? = null

    fun feed(chunk: String): List<DiagnosticDraft> {
        remainder.append(chunk)
        val complete = remainder.toString().splitToSequence('\n').toList()
        if (!remainder.endsWith("\n")) {
            remainder.clear()
            remainder.append(complete.lastOrNull().orEmpty())
            return complete.dropLast(1).flatMap(::accept)
        }
        remainder.clear()
        return complete.dropLast(1).flatMap(::accept)
    }

    fun finish(): List<DiagnosticDraft> = buildList {
        if (remainder.isNotEmpty()) addAll(accept(remainder.toString()))
        remainder.clear()
        pending?.let { add(it.toDraft()) }
        pending = null
    }

    private fun accept(rawLine: String): List<DiagnosticDraft> {
        val line = rawLine.removeSuffix("\r").replace(ANSI, "")
        val classified = classify(line)
        val current = pending
        if (current != null && classified == null && isContext(line) && current.context.size < contextLinesBefore + contextLinesAfter) {
            current.context += line
            return emptyList()
        }
        val emitted = current?.let { listOf(it.toDraft()) }.orEmpty()
        pending = classified?.let {
            Pending(
                it.first, it.second, origin, line, preceding.toMutableList()
            )
        }
        if (classified == null) remember(line)
        return emitted
    }

    private fun classify(line: String): Pair<Severity, Category>? {
        val trimmed = line.trimStart()
        if (TEST_SUMMARY.matches(trimmed) || ASSERTION.matches(trimmed)) return Severity.ERROR to Category.TEST
        return compilerError(trimmed) ?: compilerWarning(trimmed)
            ?: additionalMatcher(line) ?: exceptionHeader(trimmed)
    }

    private fun compilerError(line: String): Pair<Severity, Category>? =
        (line.startsWith("e:") || line.contains("error:", ignoreCase = true)).takeIf { it }
            ?.let { Severity.ERROR to Category.COMPILATION }

    private fun compilerWarning(line: String): Pair<Severity, Category>? =
        (line.startsWith("w:") || line.contains("warning:", ignoreCase = true)).takeIf { it }
            ?.let { Severity.WARNING to Category.COMPILATION }

    private fun additionalMatcher(line: String): Pair<Severity, Category>? {
        if (customErrorMatchers.any { it.matches(line) }) return Severity.ERROR to Category.UNKNOWN
        if (customWarningMatchers.any { it.matches(line) }) return Severity.WARNING to Category.UNKNOWN
        return null
    }

    private fun exceptionHeader(line: String): Pair<Severity, Category>? =
        line.matches(EXCEPTION_HEADER).takeIf { it }
            ?.let { Severity.ERROR to Category.TASK_EXECUTION }

    private fun isContext(line: String) =
        line.isBlank() || line.startsWith(" ") || line.startsWith("\t") || line.trimStart()
            .startsWith("^") || line.trimStart().startsWith("at ")

    private fun remember(line: String) {
        if (contextLinesBefore <= 0) return
        preceding += line
        while (preceding.size > contextLinesBefore) preceding.removeFirst()
    }

    private data class Pending(
        val severity: Severity,
        val category: Category,
        val origin: Origin,
        val message: String,
        val context: MutableList<String> = mutableListOf()
    ) {
        fun toDraft() = DiagnosticDraft(
            severity = severity,
            category = category,
            origin = origin,
            message = message,
            context = context,
            attribution = Attribution.AMBIGUOUS,
            location = if (category == Category.COMPILATION) compilerLocation(message) else null
        )
    }

    private companion object {
        // Strip terminal formatting before matching diagnostic prefixes.
        val ANSI = Regex("\\u001B\\[[0-?]*[ -/]*[@-~]")
        // Kotlin uses both path:line:column and path: (line, column) forms.
        val COMPILER_LOCATION = Regex("^(?:[ew]:\\s*)?(.+?):(?:(\\d+)(?::(\\d+))?|\\s*\\((\\d+),\\s*(\\d+)\\))(?::|\\s|$)")

        fun compilerLocation(message: String): SourceLocation? {
            val match = COMPILER_LOCATION.find(message.trimStart()) ?: return null
            val path = match.groupValues[1]
            val line = (match.groupValues[2].ifEmpty { match.groupValues[4] }).toIntOrNull()
                ?.takeIf { it > 0 } ?: return null
            val column = (match.groupValues[3].ifEmpty { match.groupValues[5] }).toIntOrNull()
                ?.takeIf { it > 0 }
            val sourcePath = if (path.startsWith("file:")) {
                runCatching { java.nio.file.Path.of(URI(path)).toString() }.getOrDefault(path)
            } else path
            return SourceLocation(sourcePath, line, column)
        }

        val TEST_SUMMARY =
            Regex(".*\\b\\d+ tests? completed.*\\b[1-9]\\d* failed\\b.*", RegexOption.IGNORE_CASE)
        val ASSERTION = Regex(
            """(?:Caused by: )?(?:\w+\.)*(?:AssertionError|AssertionFailedError|ComparisonFailure)(?::.*| at .*|$)"""
        )
        val EXCEPTION_HEADER = Regex("(?:Caused by: )?.*(?:Exception|Error)(?::.*)?")
    }
}
