package tachiyomi.domain.download.service

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.network.interceptor.RateLimitSpec
import eu.kanade.tachiyomi.network.interceptor.RequestRateLimitPolicy
import eu.kanade.tachiyomi.network.interceptor.normalizedRateLimitHost
import eu.kanade.tachiyomi.network.interceptor.topPrivateDomainOrNull
import logcat.LogPriority
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.service.SourceManager

/**
 * Concrete [RequestRateLimitPolicy] backed by the app's sources and preferences. Resolves a
 * request's target host back to the source that owns it, then asks [RateLimitResolver] for the
 * actual spec, floored by whatever minimum delay that source declares via
 * [eu.kanade.tachiyomi.source.RateLimited].
 */
@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class SourceRateLimitPolicy(
    private val sourceManager: SourceManager,
    private val resolver: RateLimitResolver,
) : RequestRateLimitPolicy {

    @Volatile
    private var cachedByHost: Map<String, RateLimitCandidate> = emptyMap()

    @Volatile
    private var cachedByDomain: Map<String, RateLimitCandidate> = emptyMap()

    @Volatile
    private var cachedAtNanos: Long? = null

    override fun specFor(host: String): RateLimitSpec {
        val normalized = host.normalizedRateLimitHost()
        val (byHost, byDomain) = indexes()
        val candidate = byHost[normalized]
            // Not this source's baseUrl host exactly, but a subdomain of the same registrable
            // domain (e.g. baseUrl example.com, request to api.example.com) - pace it as the
            // same source. It still gets its own dispatch window in the interceptor (keyed by
            // the literal host string), so this is a separate limit that happens to share the
            // source's configured delay/jitter/permits, not a merged one.
            ?: byDomain[normalized.topPrivateDomainOrNull()]
            // No installed source claims this host at all - fall back to the global default
            // spec rather than exempting it. An unrecognized host used by an installed
            // extension (e.g. a CDN on an unrelated domain) is still a real, unknown site that
            // deserves conservative pacing by default.
            ?: run {
                logWouldThrottle(normalized, resolver.resolveDefaultIgnoringToggle())
                return resolver.resolveDefault()
            }

        // A source explicitly declaring it doesn't need traffic considerations (e.g. a
        // self-hosted server) is honored regardless of novel/RateLimited status.
        if (candidate.isUnmetered) return RateLimitSpec.NONE

        // Preserve today's scope: throttling targets novel sources by default. A manga
        // source is only paced if it opts in by declaring its own RateLimited minimum.
        if (!candidate.isNovel && candidate.declaredMinimumMillis == 0L) return RateLimitSpec.NONE

        val hypothetical = resolver.resolveIgnoringToggle(candidate.sourceId, candidate.declaredMinimumMillis)
        logWouldThrottle(normalized, hypothetical)
        return resolver.resolve(candidate.sourceId, candidate.declaredMinimumMillis)
    }

    /**
     * Logs whether [host] would be paced if throttling were on, independent of whether it
     * actually is - so a request that's going through this (i.e. wasn't wrapped with
     * `rateLimitExempt()`) still leaves a trace even while someone has the throttling toggle off
     * for testing. Without this, disabling the toggle makes every real request return
     * [RateLimitSpec.NONE], which looks identical to a request that was properly exempted - the
     * one case this exists to catch.
     */
    private fun logWouldThrottle(host: String, hypothetical: RateLimitSpec) {
        if (hypothetical.delayMillis <= 0) return
        logcat(LogPriority.VERBOSE) {
            "rate-limit: $host would be throttled (delay=${hypothetical.delayMillis}ms, " +
                "permits=${hypothetical.permits}) - throttling toggle is currently " +
                (if (resolver.isThrottlingEnabled()) "ON" else "OFF")
        }
    }

    /**
     * [SourceManager.getRateLimitCandidates] re-derives its list from the full source map on
     * every call, and resolving a host requires parsing every source's baseUrl - fine once,
     * wasteful when redone on every single HTTP request a job fires off. The installed source
     * set only actually changes when an extension is installed/uninstalled, so a short cache is
     * safe: at worst a just-installed source goes unthrottled for up to [CACHE_TTL_NANOS].
     *
     * This interceptor is wired up before the source manager has loaded, and the candidate list is
     * empty until then. Caching that for the full TTL would leave a real source's requests
     * unthrottled, so an empty list is never cached.
     */
    private fun indexes(): Pair<Map<String, RateLimitCandidate>, Map<String, RateLimitCandidate>> {
        val now = System.nanoTime()
        cachedAtNanos?.let { cachedAt -> if (now - cachedAt < CACHE_TTL_NANOS) return cachedByHost to cachedByDomain }

        synchronized(this) {
            val recheckNow = System.nanoTime()
            cachedAtNanos?.let { cachedAt ->
                if (recheckNow - cachedAt < CACHE_TTL_NANOS) return cachedByHost to cachedByDomain
            }

            val candidates = sourceManager.getRateLimitCandidates()
            val hosts = candidates
                .mapNotNull { candidate ->
                    val host = candidate.baseUrl.toHttpUrlOrNull()?.host?.normalizedRateLimitHost()
                        ?: return@mapNotNull null
                    host to candidate
                }
            cachedByHost = hosts
                .groupBy({ it.first }, { it.second })
                .mapValues { (_, candidates) -> candidates.mostRestrictive() }
            cachedByDomain = hosts
                .mapNotNull { (host, candidate) -> host.topPrivateDomainOrNull()?.let { it to candidate } }
                .groupBy({ it.first }, { it.second })
                .mapValues { (_, candidates) -> candidates.mostRestrictive() }
            cachedAtNanos = if (candidates.isNotEmpty()) recheckNow else null
            return cachedByHost to cachedByDomain
        }
    }

    /**
     * Two installed sources sharing a baseUrl host (a multi-language extension variant, a custom
     * source pointed at another extension's host, etc.) can't both occupy the same index slot.
     * Rather than let map-building order silently pick a winner, prefer whichever candidate would
     * apply the most conservative pacing - erring toward throttling the shared host protects the
     * actual server even if one colliding source is misconfigured or opts out.
     */
    private fun List<RateLimitCandidate>.mostRestrictive(): RateLimitCandidate {
        val metered = filterNot { it.isUnmetered }
        val pool = metered.ifEmpty { this }
        return pool.sortedWith(
            compareByDescending<RateLimitCandidate> { it.declaredMinimumMillis }
                .thenByDescending { it.isNovel }
                .thenBy { it.sourceId },
        ).first()
    }

    private companion object {
        const val CACHE_TTL_NANOS = 5_000_000_000L // 5 seconds
    }
}
