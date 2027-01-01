package me.monori.gradle.builddiagnostics.core

import org.gradle.tooling.Failure
import org.gradle.tooling.events.problems.FileLocation
import org.gradle.tooling.events.problems.LineInFileLocation
import org.gradle.tooling.events.problems.Problem
import org.gradle.tooling.events.problems.Severity as ProblemSeverity

internal class FailureProblemsAdapter {
    fun diagnostics(failure: Failure, taskPath: String): List<DiagnosticDraft> {
        val problems = runCatching { failure.problems }.getOrNull().orEmpty().mapNotNull {
            runCatching { it.diagnostic(taskPath) }.getOrNull()
        }
        // A warning cannot explain why the task failed, even if warnings are enabled.
        if (problems.any { it.severity == Severity.ERROR } || failure.isTaskWrapper(taskPath)) {
            return problems
        }
        return listOf(
            DiagnosticDraft(
                severity = Severity.ERROR,
                category = Category.TASK_EXECUTION,
                origin = Origin.FAILURE_TREE,
                message = failure.message ?: "Task failure without a message",
                context = usefulFailureContext(failure.description),
                taskPath = taskPath,
                attribution = Attribution.EXACT,
            ),
        ) + problems
    }

    private fun Problem.diagnostic(taskPath: String): DiagnosticDraft? {
        val level = definition.severity
        if (!level.isKnown) return null
        val severity = when (level.severity) {
            ProblemSeverity.ERROR.severity -> Severity.ERROR
            ProblemSeverity.WARNING.severity -> Severity.WARNING
            else -> return null
        }
        val message = contextualLabel.contextualLabel.orEmpty().takeIf(String::isNotBlank)
            ?: details.details.orEmpty().takeIf(String::isNotBlank)
            ?: definition.id.displayName.takeIf(String::isNotBlank)
            ?: return null
        return DiagnosticDraft(
            severity = severity,
            category = category(message),
            origin = Origin.PROBLEMS_API,
            message = message,
            taskPath = taskPath,
            attribution = Attribution.EXACT,
            location = runCatching { sourceLocation() }.getOrNull(),
        )
    }

    // Gradle 8.12 exposes a single list. Newer versions separate origins from context.
    private fun Problem.sourceLocation(): SourceLocation? = locationGetters.firstNotNullOfOrNull { getter ->
        val locations = runCatching { getter.invoke(this) as? List<*> }.getOrNull().orEmpty()
        val files = locations.filterIsInstance<FileLocation>().filter { it.path.isNotBlank() }
        val source = files.filterIsInstance<LineInFileLocation>().firstOrNull { it.line > 0 }
        if (source != null) {
            SourceLocation(source.path, source.line, source.column.takeIf { it > 0 })
        } else {
            files.firstOrNull()?.let { SourceLocation(it.path) }
        }
    }

    // Intermediate failures can explain which dependency or operation failed.
    private fun Failure.isTaskWrapper(taskPath: String): Boolean {
        if (causes.isEmpty()) return false
        val prefix = "Execution failed for task '$taskPath'"
        val text = message ?: return false
        return text == "$prefix." ||
            (text.startsWith("$prefix (registered in ") && text.endsWith(")."))
    }

    private fun usefulFailureContext(description: String?): List<String> = description
        ?.lineSequence()
        ?.takeWhile { line -> !line.trimStart().startsWith("at org.gradle.") }
        ?.distinct()
        ?.take(8)
        ?.toList()
        .orEmpty()

    private fun category(message: String): Category =
        categoryRules.firstOrNull { it.matches(message) }?.category ?: Category.UNKNOWN

    private data class CategoryRule(val category: Category, val keywords: Set<String>) {
        fun matches(message: String) = keywords.any { message.contains(it, ignoreCase = true) }
    }

    private companion object {
        val locationGetters = listOf("getOriginLocations", "getLocations", "getContextualLocations")
            .mapNotNull { name -> Problem::class.java.methods.find { it.name == name && it.parameterCount == 0 } }

        val categoryRules = listOf(
            CategoryRule(Category.DEPRECATION, setOf("deprecat")),
            CategoryRule(Category.LINT, setOf("lint")),
            CategoryRule(Category.DEPENDENCY, setOf("dependenc", "resolution")),
            CategoryRule(Category.TEST, setOf("test")),
            CategoryRule(Category.COMPILATION, setOf("compil", "kotlin", "java")),
            CategoryRule(Category.CONFIGURATION, setOf("configuration")),
        )
    }
}
