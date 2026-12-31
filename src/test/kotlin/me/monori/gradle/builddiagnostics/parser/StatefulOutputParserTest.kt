package me.monori.gradle.builddiagnostics.parser

import me.monori.gradle.builddiagnostics.core.Attribution
import me.monori.gradle.builddiagnostics.core.Origin
import me.monori.gradle.builddiagnostics.core.Severity
import me.monori.gradle.builddiagnostics.core.Category
import me.monori.gradle.builddiagnostics.core.SourceLocation
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StatefulOutputParserTest {
    @Test
    fun `recognizes standalone assertions but ignores zero failed tests`() {
        val parser = StatefulOutputParser(Origin.STDERR_PARSER)
        val events = parser.feed(
            "12 tests completed, 0 failed\n" +
                "java.lang.AssertionError: expected true\n" +
                "org.opentest4j.AssertionFailedError: expected 42\n"
        ) + parser.finish()
        assertEquals(listOf(Category.TEST, Category.TEST), events.map { it.category })
    }

    @Test
    fun `captures colored Kotlin diagnostics with structured locations`() {
        val parser = StatefulOutputParser(Origin.STDERR_PARSER)
        parser.feed("\u001B[31me: file:///tmp/My%20Project/Fixture.kt:12:7 Unresolved reference\u001B[0m\n")
        val diagnostic = parser.finish().single()
        assertEquals(SourceLocation("/tmp/My Project/Fixture.kt", 12, 7), diagnostic.location)
        assertEquals(Category.COMPILATION, diagnostic.category)
        assertEquals(Attribution.AMBIGUOUS, diagnostic.attribution)
    }

    @Test
    fun `captures legacy Kotlin and Java source locations`() {
        listOf(
            "e: C:\\project\\Fixture.kt: (12, 7): Unresolved reference" to SourceLocation("C:\\project\\Fixture.kt", 12, 7),
            "src/Fixture.java:12: error: cannot find symbol" to SourceLocation("src/Fixture.java", 12),
        ).forEach { (line, expected) ->
            val parser = StatefulOutputParser(Origin.STDOUT_PARSER)
            parser.feed("$line\n")
            assertEquals(expected, parser.finish().single().location)
        }
    }

    @Test
    fun `test summary takes precedence over compiler wording`() {
        val parser = StatefulOutputParser(Origin.STDOUT_PARSER)
        parser.feed("3 tests completed, 1 failed: AssertionError: expected true\n")
        assertEquals(Category.TEST, parser.finish().single().category)
    }

    @Test
    fun `retains Kotlin diagnostic context across chunks and CRLF`() {
        val parser = StatefulOutputParser(Origin.STDERR_PARSER)
        assertTrue(parser.feed("e: Fixture.kt:1:20 Type mismatch\r").isEmpty())
        assertTrue(
            parser.feed("\n    fun broken(): String = 42\r\n                   ^\r\n").isEmpty()
        )
        val diagnostic = parser.finish().single()
        assertEquals(Severity.ERROR, diagnostic.severity)
        assertEquals(Attribution.AMBIGUOUS, diagnostic.attribution)
        assertTrue(diagnostic.context.size >= 2)
        assertContains(diagnostic.context.joinToString("\n"), "^")
    }

    @Test
    fun `keeps warnings distinct from errors`() {
        val parser = StatefulOutputParser(Origin.STDOUT_PARSER)
        parser.feed("w: deprecated API\n")
        val diagnostic = parser.finish().single()
        assertEquals(Severity.WARNING, diagnostic.severity)
    }

    @Test
    fun `captures bounded preceding context and anchored custom matches`() {
        val parser = StatefulOutputParser(
            Origin.STDOUT_PARSER,
            contextLinesBefore = 2,
            contextLinesAfter = 1,
            customErrorMatchers = listOf(Regex("^CUSTOM_FAIL: .+$")),
        )
        parser.feed("first context\nsecond context\nCUSTOM_FAIL: details\n  trailing detail\n")

        val diagnostic = parser.finish().single()
        assertEquals(Severity.ERROR, diagnostic.severity)
        assertEquals(
            listOf("first context", "second context", "  trailing detail"),
            diagnostic.context
        )
    }

    @Test
    fun `custom matchers are anchored full line matches`() {
        val parser = StatefulOutputParser(
            Origin.STDOUT_PARSER,
            customErrorMatchers = listOf(Regex("^CUSTOM_FAIL$"))
        )
        parser.feed("prefix CUSTOM_FAIL suffix\n")
        assertTrue(parser.finish().isEmpty())
    }
}
