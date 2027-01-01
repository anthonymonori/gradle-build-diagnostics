package me.monori.gradle.builddiagnostics.core

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

internal data class NormalizationLimits(
    val maxMessageBytes: Int = 4 * KiB,
    val maxContextBytes: Int = 16 * KiB,
)

/** Controls whether captured text is scrubbed before it is written to disk. */
internal enum class RedactionMode {
    /** Remove common credentials and private keys, plus consumer-supplied patterns. */
    CONSERVATIVE,
    /** Keep captured text unchanged; appropriate only for trusted local use. */
    DISABLED;

    companion object {
        fun from(value: String): RedactionMode? =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
    }
}

internal class DiagnosticNormalizer(
    private val limits: NormalizationLimits = NormalizationLimits(),
    redactionMode: RedactionMode = RedactionMode.CONSERVATIVE,
    additionalRedactions: List<Regex> = emptyList(),
    private val pathNormalizer: (String?) -> String? = { it },
) {
    private val redactions: List<Redaction> = when (redactionMode) {
        RedactionMode.CONSERVATIVE -> ConservativeRedactions.rules + additionalRedactions.map { Redaction(it) }
        RedactionMode.DISABLED -> emptyList()
    }

    fun normalize(draft: DiagnosticDraft): NormalizedDiagnostic {
        val inputMessage = stripControls(draft.message)
        val message = clean(inputMessage, limits.maxMessageBytes)
        val taskPath = draft.taskPath?.let(::cleanTaskPath)
        var truncated = message.second
        var redacted = message.third || taskPath != draft.taskPath
        var remaining = limits.maxContextBytes
        val context = buildList {
            // A key can span several context entries, including an incomplete final block.
            var insideKey = redactions.isNotEmpty() && ConservativeRedactions.endsInsideKey(inputMessage)
            for (line in draft.context) {
                if (remaining <= 0) {
                    truncated = true; break
                }
                val text = stripControls(line)
                val input = if (insideKey) "-----BEGIN PRIVATE KEY-----$text" else text
                insideKey = redactions.isNotEmpty() && ConservativeRedactions.endsInsideKey(input)
                val cleaned = clean(input, remaining)
                add(cleaned.first)
                remaining -= cleaned.first.toByteArray(StandardCharsets.UTF_8).size
                truncated = truncated || cleaned.second
                redacted = redacted || cleaned.third
            }
        }
        val location = draft.location?.let { source ->
            val path = pathNormalizer(source.path)
            // A masked path would point tools at the wrong file.
            if (redactions.any { it.pattern.containsMatchIn(source.path.orEmpty()) || it.pattern.containsMatchIn(path.orEmpty()) }) {
                redacted = true
                source.copy(path = null)
            } else source.copy(path = path)
        }
        val normalized = draft.copy(
            message = message.first,
            taskPath = taskPath,
            context = context,
            location = location
        )
        return NormalizedDiagnostic(normalized, fingerprint(normalized), truncated, redacted)
    }

    // Task identities retain their exact spelling. The JSON writer escapes control characters.
    fun cleanTaskPath(path: String): String = redact(path)

    private fun stripControls(value: String): String = value.replace(ANSI, "")
        .replace("\r\n", "\n").replace('\r', '\n')
        .filter { it == '\n' || it == '\t' || it.code >= 0x20 }

    private fun clean(value: String, byteLimit: Int): Triple<String, Boolean, Boolean> {
        var redacted = false
        val text = redact(value) { redacted = true }
        val bounded = truncateUtf8(text, byteLimit)
        return Triple(bounded.first, bounded.second, redacted)
    }

    private fun redact(value: String, onMatch: () -> Unit = {}): String {
        var text = value
        redactions.forEach { rule ->
            text = rule.pattern.replace(text) { match ->
                onMatch()
                rule.replacement(match)
            }
        }
        return text
    }

    private fun fingerprint(draft: DiagnosticDraft): String {
        val material = listOf(
            draft.severity,
            draft.category,
            draft.origin,
            draft.message,
            draft.context.joinToString("\n"),
            draft.taskPath,
            draft.location?.path,
            draft.location?.line,
            draft.location?.column
        ).joinToString("|")
        return MessageDigest.getInstance("SHA-256")
            .digest(material.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun truncateUtf8(text: String, limit: Int): Pair<String, Boolean> {
        if (text.toByteArray(StandardCharsets.UTF_8).size <= limit) return text to false
        val suffix = "…[truncated]"
        val target = (limit - suffix.toByteArray(StandardCharsets.UTF_8).size).coerceAtLeast(0)
        val out = StringBuilder()
        text.codePoints().forEach { codePoint ->
            val candidate = String(Character.toChars(codePoint))
            if ((out.toString() + candidate).toByteArray(StandardCharsets.UTF_8).size <= target) out.append(
                candidate
            )
        }
        return (out.toString() + suffix) to true
    }

    private companion object {
        // Terminal colour and formatting escape sequences are noise in durable artifacts.
        val ANSI = Regex("\\u001B\\[[0-?]*[ -/]*[@-~]")
    }
}

// Custom patterns always replace the entire match, regardless of their capture groups.
private class Redaction(
    val pattern: Regex,
    val replacement: (MatchResult) -> String = { "[REDACTED]" },
)

private object ConservativeRedactions {
    private val keyStart = Regex("-----BEGIN [A-Z ]*PRIVATE KEY-----")
    private val keyEnd = Regex("-----END [A-Z ]*PRIVATE KEY-----")

    fun endsInsideKey(text: String): Boolean {
        val start = keyStart.findAll(text).lastOrNull() ?: return false
        return keyEnd.find(text, start.range.last + 1) == null
    }

    private val privateKeys = Redaction(
        Regex("${keyStart.pattern}[\\s\\S]*?(?:${keyEnd.pattern}|\\z)")
    ) { "[REDACTED_PRIVATE_KEY]" }

    private val urlCredentials = Redaction(Regex("""(?i)(https?://)[^\s/@:]+:[^\s/@]+@""")) {
        it.groupValues[1] + "[REDACTED_CREDENTIALS]@"
    }

    private val bearerTokens = Redaction(Regex("""(?i)(authorization\s*[:=]\s*bearer\s+)[^\s,;]+""")) {
        it.groupValues[1] + "[REDACTED]"
    }

    // Preserve only the known key and separator. Values can contain colons, spaces or commas.
    private val namedSecrets = Redaction(
        Regex("""(?i)((?:api[-_]?key|token|password|secret)["']?\s*[:=]\s*)(?:"[^"]*(?:"|\z)|'[^']*(?:'|\z)|[^\s,;]+)""")
    ) { it.groupValues[1] + "[REDACTED]" }

    val rules = listOf(privateKeys, urlCredentials, bearerTokens, namedSecrets)
}
