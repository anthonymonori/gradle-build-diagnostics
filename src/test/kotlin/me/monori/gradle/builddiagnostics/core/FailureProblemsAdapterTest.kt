package me.monori.gradle.builddiagnostics.core

import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.gradle.tooling.Failure
import org.gradle.tooling.events.problems.ContextualLabel
import org.gradle.tooling.events.problems.Details
import org.gradle.tooling.events.problems.FileLocation
import org.gradle.tooling.events.problems.LineInFileLocation
import org.gradle.tooling.events.problems.Location
import org.gradle.tooling.events.problems.Problem
import org.gradle.tooling.events.problems.ProblemDefinition
import org.gradle.tooling.events.problems.ProblemId
import org.gradle.tooling.events.problems.Severity as ProblemSeverity

class FailureProblemsAdapterTest {
    private val adapter = FailureProblemsAdapter()

    @Test
    fun `prefers a source line over a path or contextual location`() {
        val error = problem(
            origins = listOf(file("other.kt"), line("src/Example.kt", 12, 3)),
            context = listOf(line("build.gradle", 1, 2)),
        )
        val diagnostic = adapter.diagnostics(failure(error), ":compile").single()
        assertEquals(Origin.PROBLEMS_API, diagnostic.origin)
        assertEquals(Severity.ERROR, diagnostic.severity)
        assertEquals(Category.COMPILATION, diagnostic.category)
        assertEquals("Compilation failed", diagnostic.message)
        assertEquals(":compile", diagnostic.taskPath)
        assertEquals(SourceLocation("src/Example.kt", 12, 3), diagnostic.location)
    }

    @Test
    fun `falls back to details and contextual file without unknown coordinates`() {
        val error = problem(label = " ", details = "Missing dependency", context = listOf(line("library.gradle", 8, -1)))
        val diagnostic = adapter.diagnostics(failure(error), ":resolve").single()
        assertEquals("Missing dependency", diagnostic.message)
        assertEquals(SourceLocation("library.gradle", 8), diagnostic.location)
    }

    @Test
    fun `uses the display name when a problem has no label or details`() {
        val error = problem(label = "", origins = listOf(file("source.kt")))
        val diagnostic = adapter.diagnostics(failure(error), ":compile").single()
        assertEquals("Problem display name", diagnostic.message)
        assertEquals(SourceLocation("source.kt"), diagnostic.location)
    }

    @Test
    fun `a warning without a location never replaces the failure`() {
        val warning = problem(ProblemSeverity.WARNING, "Deprecated option")
        val diagnostics = adapter.diagnostics(failure(warning), ":check")
        assertEquals(listOf(Origin.FAILURE_TREE, Origin.PROBLEMS_API), diagnostics.map { it.origin })
        assertEquals(listOf(Severity.ERROR, Severity.WARNING), diagnostics.map { it.severity })
        assertEquals("Task failed", diagnostics.first().message)
        assertEquals(Category.DEPRECATION, diagnostics.last().category)
        assertNull(diagnostics.last().location)
    }

    @Test
    fun `a structured error still replaces the fallback when there are warnings`() {
        val warning = problem(ProblemSeverity.WARNING, "Deprecated option")
        val diagnostics = adapter.diagnostics(failure(problem(), warning), ":check")
        assertEquals(listOf(Severity.ERROR, Severity.WARNING), diagnostics.map { it.severity })
        assertEquals(listOf(Origin.PROBLEMS_API, Origin.PROBLEMS_API), diagnostics.map { it.origin })
    }

    @Test
    fun `advice and unavailable problems fall back to the failure tree`() {
        val advice = problem(ProblemSeverity.ADVICE)
        val unavailable = proxy<Failure> {
            if (it == "getProblems") throw UnsupportedOperationException()
            failureField(it)
        }
        for (failure in listOf(failure(advice), unavailable)) {
            assertEquals(Origin.FAILURE_TREE, adapter.diagnostics(failure, ":check").single().origin)
        }
    }

    private fun failure(vararg problems: Problem) = proxy<Failure> {
        if (it == "getProblems") problems.toList() else failureField(it)
    }

    private fun failureField(name: String): Any? = when (name) {
        "getMessage" -> "Task failed"
        "getCauses" -> emptyList<Failure>()
        else -> null
    }

    private fun problem(
        severity: ProblemSeverity = ProblemSeverity.ERROR,
        label: String = "Compilation failed",
        details: String = "",
        origins: List<Location> = emptyList(),
        context: List<Location> = emptyList(),
    ) = proxy<Problem> { method ->
        when (method) {
            "getDefinition" -> proxy<ProblemDefinition> {
                when (it) {
                    "getSeverity" -> severity
                    "getId" -> proxy<ProblemId> { "Problem display name" }
                    else -> null
                }
            }
            "getContextualLabel" -> ContextualLabel { label }
            "getDetails" -> Details { details }
            "getLocations" -> origins + context
            "getOriginLocations" -> origins
            "getContextualLocations" -> context
            else -> null
        }
    }

    private fun file(path: String) = FileLocation { path }

    private fun line(path: String, line: Int, column: Int) = proxy<LineInFileLocation> {
        when (it) {
            "getPath" -> path
            "getLine" -> line
            "getColumn" -> column
            else -> null
        }
    }

    // Bind to the real Tooling API interfaces present in each Gradle matrix job.
    private inline fun <reified T> proxy(crossinline value: (String) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            value(method.name)
        } as T
}
