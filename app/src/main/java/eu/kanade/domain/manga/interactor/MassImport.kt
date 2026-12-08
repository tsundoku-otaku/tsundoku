package eu.kanade.domain.manga.interactor

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.massimport.DeeplinkResolver
import eu.kanade.tachiyomi.data.massimport.PackageManagerDeeplinkResolver
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.jsplugin.JsPluginManager
import eu.kanade.tachiyomi.jsplugin.source.JsSource
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.isNovelSource
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.source.normalizeSourcePath
import kotlinx.coroutines.Dispatchers
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Helper for the URL-based mass import flow. Provides URL parsing/analysis and per-URL novel
 * resolution. The actual batched import is executed by
 * [eu.kanade.tachiyomi.data.massimport.MassImportJob].
 */
@SingleIn(AppScope::class)
class MassImport(
    private val sourceManager: SourceManager,
    private val networkToLocalManga: NetworkToLocalManga,
    private val mangaRepository: MangaRepository,
    private val sourcePreferences: SourcePreferences,
    private val deeplinkResolverFactory: () -> DeeplinkResolver,
    private val uninstalledSourceBaseUrls: () -> Map<Long, String>,
) {
    @Inject
    constructor(
        sourceManager: SourceManager,
        networkToLocalManga: NetworkToLocalManga,
        mangaRepository: MangaRepository,
        sourcePreferences: SourcePreferences,
        extensionManager: Lazy<ExtensionManager>,
        jsPluginManager: Lazy<JsPluginManager>,
    ) : this(
        sourceManager = sourceManager,
        networkToLocalManga = networkToLocalManga,
        mangaRepository = mangaRepository,
        sourcePreferences = sourcePreferences,
        deeplinkResolverFactory = { PackageManagerDeeplinkResolver() },
        uninstalledSourceBaseUrls = {
            extensionManager.value.availableExtensionsFlow.value
                .flatMap { it.sources }
                .associate { it.id to it.baseUrl } +
                jsPluginManager.value.availablePlugins.value.associate { it.sourceId() to it.site }
        },
    )

    private val missingSourceHostLogCache = ConcurrentHashMap<String, Boolean>()

    companion object {
        private val SCHEME_START = Regex("https?://", RegexOption.IGNORE_CASE)
        private val SCHEME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+\\-.]*://")
        private val SCHEMELESS_URL = Regex("(?:[a-z0-9-]+\\.)+[a-z]{2,}(?::\\d+)?(?:[/?#].*)?", RegexOption.IGNORE_CASE)
        private const val FIELD_SEPARATORS = ",;|`\"'<>[]{}"
        private const val URL_TERMINATORS = "\"<>`"
        private const val LIST_SEPARATORS = ",;|"

        private const val UNICODE_TERMINATORS =
            "“”„‘’‚«»‹›「」『』、。！＂＇，：；？"
        private const val SENTENCE_PUNCTUATION = ".:!?"
        private const val OPENERS = "([{"
        private const val CLOSERS = ")]}"
        private const val FIELD_OPENERS = ",;|[{(:="

        // A scheme right after one of these belongs to the URL (redirect links).
        private const val EMBEDDED_SCHEME_PREFIX = "=?&#"

        // Path segments archive services put before the archived URL (web.archive.org/web/2020/...).
        private val ARCHIVE_SEGMENT =
            Regex("\\d{1,14}(?:[a-z]{2}_)?|\\*|newest|oldest|timegate|timemap", RegexOption.IGNORE_CASE)
        private val ARCHIVE_HOST =
            Regex("(?:[\\w-]+\\.)*archive\\.(?:org|ph|today|is|li|vn|fo|md)", RegexOption.IGNORE_CASE)

        fun tokenizeLine(line: String): List<String> = scan(line, keepFields = true)

        fun storedUrlMatches(path: String, storedUrl: String, absoluteRequest: Boolean = false): Boolean {
            val (requestPath, requestQuery, parsedAbsolute) = matchKey(path)
            val requestAbsolute = absoluteRequest || parsedAbsolute
            val (storedPath, storedQuery, storedAbsolute) = matchKey(storedUrl)
            if (requestPath.isEmpty() && requestQuery.isEmpty()) return false
            if (storedPath.isEmpty() && storedQuery.isEmpty()) return false
            // A slash inside a query value must not make a path-boundary match.
            if (requestQuery != storedQuery) return false
            if (requestPath == storedPath) return true
            if (requestAbsolute && storedAbsolute) return false
            if (requestPath.isEmpty() || storedPath.isEmpty()) return false
            return requestPath.endsWith("/$storedPath") || storedPath.endsWith("/$requestPath")
        }

        private fun matchKey(url: String): Triple<String, String, Boolean> {
            val trimmed = url.trim()
            val parsed = runCatching {
                val uri = URI(trimmed)
                if (uri.host == null) null else (uri.rawPath ?: "") to (uri.rawQuery ?: "")
            }.getOrNull()
            val (path, query) = parsed ?: trimmed.substringBefore('#').let {
                it.substringBefore('?') to it.substringAfter('?', "")
            }
            return Triple(path.trim('/'), query, parsed != null)
        }

        fun urlTokens(line: String): List<String> = scan(line, keepFields = false)

        fun isHttpUrl(token: String): Boolean {
            val bodyStart = schemeLength(token, 0)
            if (bodyStart == 0 || bodyStart == token.length) return false
            val c = token[bodyStart]
            return c.isLetterOrDigit() || c == '['
        }

        // Null for plain text such as CSV columns, which is not worth listing as invalid.
        fun invalidTokenReason(token: String): String? = when {
            "://" in token -> "Not a valid URL"
            SCHEMELESS_URL.matches(token) && ('/' in token || token.startsWith("www.", ignoreCase = true)) ->
                "Missing http:// or https://"
            else -> null
        }

        private fun schemeLength(s: String, at: Int): Int = when {
            s.regionMatches(at, "https://", 0, 8, ignoreCase = true) -> 8
            s.regionMatches(at, "http://", 0, 7, ignoreCase = true) -> 7
            else -> 0
        }

        private fun closesQuote(line: String, next: Int): Boolean {
            val c = line.getOrNull(next) ?: return true
            if (isBreak(c) || c in URL_TERMINATORS || c in LIST_SEPARATORS || c in ")]}") return true
            return c in ".!?:" && line.getOrNull(next + 1).let { it == null || isBreak(it) }
        }

        private fun isBreak(c: Char): Boolean =
            Character.isWhitespace(c) ||
                Character.isSpaceChar(c) ||
                c in '\u200B'..'\u200D' ||
                c == '\u2060' ||
                c == '\uFEFF' ||
                c == '\u180E' ||
                c in UNICODE_TERMINATORS

        private fun scan(rawLine: String, keepFields: Boolean): List<String> {
            // JSON encoders commonly escape slashes.
            val line = if ("\\/" in rawLine) rawLine.replace("\\/", "/") else rawLine
            val starts = mutableListOf<Int>()
            val ends = mutableListOf<Int>()
            var from = 0
            var previousEnd = -1
            while (from < line.length) {
                val start = SCHEME_START.find(line, from)?.range?.first ?: break
                // "hhttps://" is a typo, but a scheme right where the previous URL ended is two glued URLs.
                if (start > 0 && start != previousEnd && line[start - 1].isLetterOrDigit()) {
                    from = start + schemeLength(line, start)
                    continue
                }
                val end = urlEnd(line, start)
                if (end > start + schemeLength(line, start)) {
                    starts += start
                    ends += end
                }
                previousEnd = end
                from = end
            }

            // A URL alone on its line or among other URLs keeps its sentence punctuation.
            var last = 0
            var prose = false
            for (i in starts.indices) {
                if (hasWordChar(line, last, starts[i])) prose = true
                last = ends[i]
            }
            if (hasWordChar(line, last, line.length)) prose = true

            val tokens = ArrayList<String>(starts.size)
            last = 0
            for (i in starts.indices) {
                if (keepFields) addFields(line, last, starts[i], tokens)
                val quoted = isQuotedField(line, starts[i], ends[i])
                val singleQuoted = line.getOrNull(starts[i] - 1) == '\''
                val url = cleanUrl(line, starts[i], ends[i], singleQuoted, prose && !quoted, quoted)
                if (keepFields || isHttpUrl(url)) tokens += url
                last = ends[i]
            }
            if (keepFields) addFields(line, last, line.length, tokens)
            return tokens
        }

        private fun urlEnd(line: String, start: Int): Int {
            val bodyStart = start + schemeLength(line, start)
            val quote = line.getOrNull(start - 1)?.takeIf { it == '"' || it == '\'' }
            var parenDepth: Int? = 0
            for (i in bodyStart until line.length) {
                val c = line[i]
                if (isBreak(c) || c in URL_TERMINATORS || (c == quote && closesQuote(line, i + 1))) return i
                if (quote == null && c in LIST_SEPARATORS && separatorEndsUrl(line, c, i + 1, start, parenDepth)) {
                    return i
                }
                if (i > bodyStart &&
                    schemeLength(line, i) > 0 &&
                    !isEmbeddedScheme(line, bodyStart, i) &&
                    (quote == null || line[i - 1] !in LIST_SEPARATORS)
                ) {
                    return i
                }
                parenDepth = when (c) {
                    '?', '#' -> null
                    '(' -> parenDepth?.plus(1)
                    ')' -> parenDepth?.let { maxOf(it - 1, 0) }
                    else -> parenDepth
                }
            }
            return line.length
        }

        // Only archive links embed a scheme after a slash (archive.ph/https://..., web/2020/https://...).
        private fun isEmbeddedScheme(line: String, bodyStart: Int, at: Int): Boolean {
            val prev = line[at - 1]
            if (prev in EMBEDDED_SCHEME_PREFIX) return true
            if (prev != '/') return false
            val hostEnd = line.indexOf('/', bodyStart).takeIf { it in bodyStart until at } ?: return false
            if (!ARCHIVE_HOST.matches(line.subSequence(bodyStart, hostEnd))) return false
            val segmentStart = line.lastIndexOf('/', at - 2) + 1
            if (segmentStart <= bodyStart) return true
            return ARCHIVE_SEGMENT.matches(line.subSequence(segmentStart, at - 1))
        }

        // Paths and query values can hold separators, so only a clear field boundary ends the URL.
        private fun separatorEndsUrl(
            line: String,
            separator: Char,
            next: Int,
            urlStart: Int,
            parenDepth: Int?,
        ): Boolean {
            val n = line.getOrNull(next) ?: return true
            if (isBreak(n) || n in URL_TERMINATORS || n == '\'' || schemeLength(line, next) > 0) return true
            if (n == '_' || n == '%') return false
            if (precedingSeparator(line, urlStart) == separator) return parenDepth == null || parenDepth == 0
            if (separator == ',' && parenDepth != null) return parenDepth == 0
            if (separator == '|' || n.isDigit()) return false
            for (j in next until line.length) {
                val c = line[j]
                if (c == '=' || c == '&') return false
                if (isBreak(c) || c in URL_TERMINATORS || c in LIST_SEPARATORS || c == '#') break
            }
            return separator == ';' || n.isUpperCase()
        }

        private fun isQuotedField(line: String, start: Int, end: Int): Boolean {
            val quote = line.getOrNull(start - 1) ?: return false
            if ((quote != '"' && quote != '\'') || line.getOrNull(end) != quote) return false
            var b = start - 2
            if (b >= 0 && !isBreak(line[b])) return true
            while (b >= 0 && isBreak(line[b])) b--
            return b < 0 || line[b] in FIELD_OPENERS
        }

        private fun precedingSeparator(line: String, urlStart: Int): Char? =
            line.getOrNull(urlStart - 1)?.takeIf { it in LIST_SEPARATORS }

        private fun cleanUrl(
            line: String,
            start: Int,
            end: Int,
            singleQuoted: Boolean,
            prose: Boolean,
            quoted: Boolean,
        ): String {
            val bodyStart = start + schemeLength(line, start)
            val opens = IntArray(OPENERS.length)
            val closes = IntArray(CLOSERS.length)
            for (i in bodyStart until end) {
                val o = OPENERS.indexOf(line[i])
                if (o >= 0) opens[o]++
                val c = CLOSERS.indexOf(line[i])
                if (c >= 0) closes[c]++
            }
            var apostrophes = 0
            for (i in bodyStart until end) if (line[i] == '\'') apostrophes++
            val emphasis = line.getOrNull(start - 1)?.takeIf { it == '*' || it == '_' }
            var emphasisLeft = 0
            while (emphasis != null && start - 1 - emphasisLeft >= 0 && line[start - 1 - emphasisLeft] == emphasis) {
                emphasisLeft++
            }
            var e = end
            while (e > bodyStart) {
                val ch = line[e - 1]
                val k = CLOSERS.indexOf(ch)
                val o = OPENERS.indexOf(ch)
                when {
                    ch in LIST_SEPARATORS && !quoted -> {}
                    o >= 0 -> opens[o]--
                    prose && ch in SENTENCE_PUNCTUATION -> {}
                    ch in SENTENCE_PUNCTUATION && e - 2 >= bodyStart && unbalanced(line[e - 2], opens, closes) -> {}
                    ch == emphasis && emphasisLeft > 0 -> emphasisLeft--
                    ch == '\'' && (singleQuoted || apostrophes % 2 == 1) -> apostrophes--
                    k >= 0 && closes[k] > opens[k] -> closes[k]--
                    else -> break
                }
                e--
            }
            return line.substring(start, bodyStart).lowercase() + line.substring(bodyStart, e)
        }

        private fun unbalanced(ch: Char, opens: IntArray, closes: IntArray): Boolean {
            val k = CLOSERS.indexOf(ch)
            return k >= 0 && closes[k] > opens[k]
        }

        private fun hasWordChar(line: String, from: Int, to: Int): Boolean {
            for (i in from until to) if (line[i].isLetterOrDigit()) return true
            return false
        }

        private fun addFields(line: String, from: Int, to: Int, into: MutableList<String>) {
            var fieldStart = from
            for (i in from..to) {
                if (i == to || isBreak(line[i]) || line[i] in FIELD_SEPARATORS) {
                    if (i > fieldStart) into += line.substring(fieldStart, i)
                    fieldStart = i + 1
                }
            }
        }
    }

    suspend fun resolveMangaUrl(url: String, path: String, source: CatalogueSource): Manga {
        val inputUrl = normalizeSourcePath(source, path)
        // No search-by-URL or slash-toggle fallbacks here: they never resolved anything reliably
        // and their failures (e.g. UnknownHostException from a slash-less baseUrl + url concat)
        // masked the real error from the direct details fetch. Deeplink-shaped URLs are already
        // resolved to their canonical path by the caller before path is passed in here.
        val sManga = source.getMangaUpdate(
            eu.kanade.tachiyomi.source.model.SManga.create().apply {
                this.url = inputUrl
            },
            emptyList(),
            fetchDetails = true,
            fetchChapters = false,
        ).manga

        try {
            val resolvedUrl = runCatching { sManga.url }.getOrNull().orEmpty()
            sManga.url = if (resolvedUrl.isBlank()) path else normalizeSourcePath(source, resolvedUrl)
        } catch (_: UninitializedPropertyAccessException) {
            sManga.url = path
        }

        try {
            @Suppress("UNUSED_VARIABLE")
            val titleCheck = sManga.title
        } catch (_: UninitializedPropertyAccessException) {
            throw Exception("Extension failed to parse novel title from $url")
        }

        return networkToLocalManga(sManga.toDomainManga(source.id, source.isNovelSource()))
    }

    suspend fun favoriteMatcher(favorites: Map<Long, List<Pair<Long, String>>>): (String) -> List<Long> {
        val all = getAllSources()
        val byHost = HashMap<String, MutableList<Int>>()
        val byHostSuffix = HashMap<String, MutableList<Int>>()
        all.forEachIndexed { index, source ->
            val host = baseHostOf(getSourceBaseUrl(source)) ?: return@forEachIndexed
            byHost.getOrPut(host) { mutableListOf() } += index
            for (suffix in hostSuffixes(host)) byHostSuffix.getOrPut(suffix) { mutableListOf() } += index
        }
        val uninstalledByHost = uninstalledFavoritesByHost(favorites)
        return matcher@{ url ->
            val urlHost = hostOf(url)
            if (urlHost.isNullOrEmpty()) return@matcher emptyList()
            // A source on a parent or child host only counts when import would pick it.
            val parentHosts = hostSuffixes(urlHost).drop(1)
            val nearby = (byHostSuffix[urlHost].orEmpty() + parentHosts.flatMap { byHost[it].orEmpty() })
                .distinct()
                .sorted()
                .map { all[it] }
            val exactHost = byHost[urlHost].orEmpty().map { all[it] }
            val sources = findMatchingSources(url, exactHost) + listOfNotNull(findMatchingSource(url, nearby))
            val installed = sources.distinctBy { it.id }.flatMap { source ->
                val candidates = favorites[source.id] ?: return@flatMap emptyList()
                val path = extractPathFromUrl(url, getSourceBaseUrl(source), source)
                val rawQuery = runCatching { URI(url).rawQuery }.getOrNull()
                val key = if (rawQuery.isNullOrEmpty()) path else path.substringBefore('?') + "?" + rawQuery
                candidates.filter { (_, stored) ->
                    storedUrlMatches(key, stored, absoluteRequest = true)
                }.map { it.first }
            }
            val uninstalled = uninstalledByHost[urlHost]?.let { candidates ->
                candidates.filter { (_, stored) -> storedUrlMatches(url, stored) }.map { it.first }
            }.orEmpty()
            (installed + uninstalled).distinct()
        }
    }

    private suspend fun uninstalledFavoritesByHost(
        favorites: Map<Long, List<Pair<Long, String>>>,
    ): Map<String, List<Pair<Long, String>>> {
        val uninstalled = favorites.filterKeys { sourceManager.get(it) == null }
        if (uninstalled.isEmpty()) return emptyMap()
        val baseUrls = uninstalledSourceBaseUrls()
        val byHost = HashMap<String, MutableList<Pair<Long, String>>>()
        for ((sourceId, candidates) in uninstalled) {
            val baseHost = baseUrls[sourceId]?.let { baseHostOf(it) }
            for (favorite in candidates) {
                val host = hostOf(favorite.second.trim()) ?: baseHost ?: continue
                byHost.getOrPut(host) { mutableListOf() } += favorite
            }
        }
        return byHost
    }

    private fun hostSuffixes(host: String): List<String> =
        generateSequence(host) { it.substringAfter('.', "").ifEmpty { null } }.toList()

    private fun baseHostOf(rawBase: String): String? = runCatching {
        URI(if (rawBase.startsWith("http")) rawBase else "https://$rawBase").host?.lowercase()?.removePrefix("www.")
    }.getOrNull()

    private suspend fun getAllSources(): List<CatalogueSource> {
        return sourceManager.getAll().filterIsInstance<CatalogueSource>().filter { it is HttpSource || it is JsSource }
    }

    // Single source-matching algorithm shared by the analysis preview and the worker
    // (MassImportJob delegates here) so the dialog's "valid" classification can't disagree with
    // what the import actually resolves. Host + path-prefix match, not a raw string startsWith:
    // startsWith broke on www./mirror-subdomain differences.
    fun findMatchingSource(
        url: String,
        sources: List<CatalogueSource>,
        preferredSourceId: Long? = null,
    ): CatalogueSource? {
        val matchingSources = findMatchingSources(url, sources)

        if (matchingSources.isEmpty()) {
            val urlHost = hostOf(url)
            if (urlHost == null || missingSourceHostLogCache.putIfAbsent(urlHost, true) == null) {
                logcat(LogPriority.WARN) { "MassImport: No source match for host=$urlHost" }
            }
            return null
        }
        if (matchingSources.size == 1) return matchingSources.first()

        // Prefer the caller's source (e.g. the currently browsed source) when it matches.
        if (preferredSourceId != null) {
            matchingSources.firstOrNull { it.id == preferredSourceId }?.let { return it }
        }

        val enabledLanguages = sourcePreferences.enabledLanguages.get()
        val disabledSources = sourcePreferences.disabledSources.get()
        val enabledSources = matchingSources.filter {
            it.lang in enabledLanguages && it.id.toString() !in disabledSources
        }
        val bestLangSources = if (enabledSources.isNotEmpty()) enabledSources else matchingSources
        val kotlinSources = bestLangSources.filter { it !is JsSource }

        return kotlinSources.firstOrNull() ?: bestLangSources.first()
    }

    private fun hostOf(url: String): String? = try {
        URI(url).host?.lowercase()?.removePrefix("www.")
    } catch (_: Exception) {
        null
    }

    fun findMatchingSources(url: String, sources: List<CatalogueSource>): List<CatalogueSource> {
        val urlHost = hostOf(url)
        return sources.filter { source ->
            try {
                val rawBase = getSourceBaseUrl(source)
                val baseForUri = if (rawBase.startsWith("http")) rawBase else "https://$rawBase"
                val baseUri = URI(baseForUri)
                val baseHost = baseUri.host?.lowercase()?.removePrefix("www.")
                val basePath = baseUri.path?.trimEnd('/')
                if (baseHost.isNullOrEmpty() || urlHost.isNullOrEmpty()) return@filter false

                val hostMatches = urlHost == baseHost ||
                    urlHost.endsWith(".$baseHost") ||
                    baseHost.endsWith(".$urlHost")
                if (!hostMatches) return@filter false

                if (!basePath.isNullOrBlank() && basePath != "/") {
                    val urlPath = URI(url).path ?: ""
                    urlPath.startsWith(basePath)
                } else {
                    true
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    fun getSourceBaseUrl(source: CatalogueSource): String {
        return when (source) {
            is HttpSource -> source.baseUrl
            is JsSource -> source.baseUrl
            else -> ""
        }
    }

    fun extractPathFromUrl(url: String, baseUrl: String, source: CatalogueSource? = null): String {
        // The source was already matched to this URL by the caller, so whenever the URL parses
        // as an absolute URL just take its path + query. Comparing hosts here breaks on
        // www./mirror-subdomain mismatches (e.g. sonicmtl.com vs www.sonicmtl.com) and used to
        // leak the host into the path, producing requests like "https://www.sonicmtl.comsonicmtl.com/...".
        val extractedPath = try {
            val urlUri = URI(url)
            if (urlUri.host != null) {
                buildString {
                    append(urlUri.rawPath ?: "")
                    val q = urlUri.rawQuery
                    if (!q.isNullOrBlank()) {
                        append('?')
                        append(q)
                    }
                }
            } else {
                extractPathFallback(url, baseUrl)
            }
        } catch (_: Exception) {
            extractPathFallback(url, baseUrl)
        }

        val rawPath = source?.let { normalizeSourcePath(it, extractedPath) } ?: extractedPath
        return normalizeUrl(rawPath, keepTrailingSlash = source is JsSource)
    }

    /**
     * String-based path extraction for URLs that [URI] can't parse. Preserves path casing and
     * never leaks the host into the returned path even when it doesn't match [baseUrl].
     */
    private fun extractPathFallback(url: String, baseUrl: String): String {
        val schemeRegex = Regex("^[a-zA-Z][a-zA-Z0-9+\\-.]*://")
        val rawUrl = url.trim().replace(schemeRegex, "")
        val normalizedUrl = rawUrl.removePrefix("www.")
        val normalizedBase = baseUrl.trim().replace(schemeRegex, "")
            .removePrefix("www.")
            .removeSuffix("/")

        if (normalizedUrl.startsWith(normalizedBase, ignoreCase = true)) {
            return normalizedUrl.substring(normalizedBase.length)
        }

        // Host mismatch (mirror/subdomain): drop everything before the first slash.
        val slashIndex = normalizedUrl.indexOf('/')
        return if (slashIndex >= 0) normalizedUrl.substring(slashIndex) else normalizedUrl
    }

    // LNReader plugins validate their own path shapes, often with a trailing slash.
    fun normalizeUrl(url: String, keepTrailingSlash: Boolean = false): String {
        return url.let { if (keepTrailingSlash) it else it.trimEnd('/') }
            .substringBefore('#')
            .replace(Regex("(?<!:)//+"), "/")
    }

    fun parseUrls(text: String): List<String> {
        return text.lineSequence()
            .flatMap { urlTokens(it).asSequence() }
            .distinctBy { urlDedupKey(it) }
            .toList()
    }

    data class UrlAnalysisResult(
        val validUrls: List<String>,
        val invalidUrls: List<Pair<String, String>>,
        val duplicateUrls: List<String>,
        val alreadyInLibrary: List<String>,
    ) {
        val totalValid get() = validUrls.size
    }

    suspend fun analyzeUrls(text: String): UrlAnalysisResult = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val novelSources = getAllSources()
        val deeplinkResolver = deeplinkResolverFactory()
        val libraryUrlIndex = try {
            mangaRepository.getFavoriteSourceAndUrl().toSet()
        } catch (_: Exception) {
            emptySet()
        }

        val rawLines = text.lineSequence().flatMap { tokenizeLine(it).asSequence() }
        val validUrls = mutableListOf<String>()
        val invalidUrls = mutableListOf<Pair<String, String>>()
        val duplicateUrls = mutableListOf<String>()
        val alreadyInLibrary = mutableListOf<String>()
        val seenKeys = mutableSetOf<String>()

        for (line in rawLines) {
            if (!isHttpUrl(line)) {
                invalidTokenReason(line)?.let { invalidUrls.add(line to it) }
                continue
            }

            val key = urlDedupKey(line)
            if (key in seenKeys) {
                duplicateUrls.add(line)
                continue
            }
            seenKeys.add(key)

            val source = findMatchingSource(line, novelSources)
            if (source == null) {
                invalidUrls.add(line to "No matching source")
                continue
            }
            if (!deeplinkResolver.isDeeplinkUrl(source, line)) {
                val path = extractPathFromUrl(line, getSourceBaseUrl(source), source)
                if (libraryUrlIndex.contains(source.id to path)) {
                    alreadyInLibrary.add(line)
                    continue
                }
            }

            validUrls.add(line)
        }

        UrlAnalysisResult(validUrls, invalidUrls, duplicateUrls, alreadyInLibrary)
    }

    private fun urlDedupKey(url: String): String {
        return try {
            val uri = URI(url.trim())
            buildString {
                append(uri.host?.lowercase() ?: "")
                append(uri.rawPath?.trimEnd('/') ?: "")
                val q = uri.rawQuery
                if (!q.isNullOrBlank()) append('?').append(q)
            }
        } catch (_: Exception) {
            // Unparseable URL: lowercase only the host, preserve case-sensitive path.
            val noScheme = url.trim().replace(SCHEME_REGEX, "")
            val slash = noScheme.indexOf('/')
            val key = if (slash < 0) {
                noScheme.lowercase()
            } else {
                noScheme.substring(0, slash).lowercase() + noScheme.substring(slash)
            }
            key.removeSuffix("/")
        }
    }
}

private fun eu.kanade.tachiyomi.source.model.SManga.toDomainManga(sourceId: Long, isNovel: Boolean = false): Manga {
    return Manga.create().copy(
        url = url,
        title = title,
        artist = artist,
        author = author,
        description = description,
        genre = genre?.split(", ") ?: emptyList(),
        status = status.toLong(),
        thumbnailUrl = thumbnail_url,
        initialized = initialized,
        source = sourceId,
        isNovel = isNovel,
    )
}
