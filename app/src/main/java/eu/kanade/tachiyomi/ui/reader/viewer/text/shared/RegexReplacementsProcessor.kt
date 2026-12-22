package eu.kanade.tachiyomi.ui.reader.viewer.text.shared

import eu.kanade.presentation.reader.settings.RegexReplacement
import eu.kanade.presentation.reader.settings.SnippetJson
import eu.kanade.presentation.reader.settings.categoryGatePasses
import eu.kanade.presentation.reader.settings.decodeCategoriesOrEmpty
import eu.kanade.presentation.reader.settings.inDisplayOrder
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import logcat.LogPriority
import logcat.logcat
import java.util.Collections
import java.util.LinkedHashMap

object RegexReplacementsProcessor {

    private class CompiledRule(
        val regex: Regex,
        val replacement: String,
        val isRegex: Boolean,
    ) {
        val key: String get() = "${regex.options.sorted()}\u0000${regex.pattern}"
    }

    @Volatile
    internal var ruleTimeoutMs: Long = DEFAULT_REGEX_TIMEOUT_MS

    // A rule is skipped while any of its timed-out matches still runs. One whose matches all complete
    // was only slow and runs again, until it times out MAX_TIMEOUTS times; one stopped by its deadline
    // or failing late stays off. Both last until its pattern changes.
    private class TimeoutState {
        // Timed-out matches not yet finished. A late finish can be counted before its timeout is.
        var running = 0
        var timeouts = 0
        var disabled = false
    }

    private val timeoutStates = HashMap<String, TimeoutState>()
    private val timeoutLock = Any()

    internal fun isTimedOut(key: String) = synchronized(timeoutLock) {
        timeoutStates[key]?.let { it.disabled || it.running > 0 } == true
    }

    internal fun recordTimeout(key: String) = synchronized(timeoutLock) {
        val state = timeoutStates.getOrPut(key) { TimeoutState() }
        state.running++
        if (++state.timeouts >= MAX_TIMEOUTS) state.disabled = true
    }

    internal fun recordLateFinish(key: String, completed: Boolean) = synchronized(timeoutLock) {
        val state = timeoutStates.getOrPut(key) { TimeoutState() }
        state.running--
        if (!completed) state.disabled = true
    }

    private const val MAX_TIMEOUTS = 2

    private val cache: MutableMap<String, List<CompiledRule>> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, List<CompiledRule>>(16, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, List<CompiledRule>>,
                ) = size > 16
            },
        )

    fun apply(content: String, preferences: ReaderPreferences): String {
        if (!preferences.novelRegexEnabled.get()) return content
        val rulesJson = preferences.novelRegexReplacements.get()
        if (rulesJson.isBlank() || rulesJson == "[]") return content
        val categoriesJson = preferences.novelRegexCategories.get()
        val cacheKey = "$categoriesJson\u0000$rulesJson"

        val compiled = synchronized(cache) {
            cache[cacheKey] ?: compile(rulesJson, categoriesJson).also { cache[cacheKey] = it }
        }

        var result = content
        for (rule in compiled) {
            if (rule.isRegex && isTimedOut(rule.key)) continue
            try {
                result = run(rule, result)
            } catch (e: RegexTimeoutException) {
                logcat(LogPriority.WARN) {
                    "Regex '${rule.regex.pattern}' timed out, skipped until it finishes or its pattern changes"
                }
            } catch (e: StackOverflowError) {
                logcat(LogPriority.WARN) {
                    "Regex '${rule.regex.pattern}' overflowed the stack, disabled until its pattern changes"
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return result
            } catch (e: Exception) {
                logcat(LogPriority.WARN) { "Regex replacement failed: ${e.message}" }
            }
        }
        return result
    }

    /**
     * Runs [rule] on [input] the way [apply] does, for the rule editor. Blocks for up to the rule timeout, so call
     * it off the main thread. Throws [RegexTimeoutException] when it times out now and [RegexDisabledException] when it
     * timed out earlier.
     */
    fun test(rule: RegexReplacement, input: String): String {
        val compiled = compileRule(rule)
        if (compiled.isRegex && isTimedOut(compiled.key)) throw RegexDisabledException()
        return run(compiled, input)
    }

    private fun run(rule: CompiledRule, input: String): String {
        if (!rule.isRegex) return rule.regex.replace(input, rule.replacement)
        val key = rule.key
        try {
            return rule.regex.replaceWithTimeout(input, rule.replacement, ruleTimeoutMs) { completed ->
                recordLateFinish(key, completed)
            }
        } catch (e: RegexTimeoutException) {
            recordTimeout(key)
            throw e
        } catch (e: StackOverflowError) {
            synchronized(timeoutLock) { timeoutStates.getOrPut(key) { TimeoutState() }.disabled = true }
            throw e
        }
    }

    private fun compileRule(rule: RegexReplacement): CompiledRule {
        val options = if (rule.caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
        val compiledRegex = if (rule.isRegex) {
            Regex(rule.pattern, options)
        } else {
            val escapedPattern = Regex.escape(rule.pattern)
            val boundedPattern = if (rule.matchWholeWord) {
                "(?<![\\p{L}\\p{N}_])(?:$escapedPattern)(?![\\p{L}\\p{N}_])"
            } else {
                escapedPattern
            }
            Regex(boundedPattern, options)
        }
        val replacement = if (rule.isRegex) rule.replacement else Regex.escapeReplacement(rule.replacement)
        return CompiledRule(compiledRegex, replacement, rule.isRegex)
    }

    private fun compile(json: String, categoriesJson: String): List<CompiledRule> {
        return try {
            val rules: List<RegexReplacement> = SnippetJson.decodeFromString(json)
            val categories = decodeCategoriesOrEmpty(categoriesJson)
            rules.inDisplayOrder(categories) { it.categoryId }.mapNotNull { rule ->
                if (!rule.enabled || rule.pattern.isBlank()) return@mapNotNull null
                if (!categoryGatePasses(rule.categoryId, categories)) return@mapNotNull null
                try {
                    compileRule(rule)
                } catch (e: Exception) {
                    logcat(LogPriority.WARN) { "Failed to compile regex for '${rule.title}': ${e.message}" }
                    null
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.WARN) { "Failed to parse regex replacements: ${e.message}" }
            emptyList()
        }
    }
}
