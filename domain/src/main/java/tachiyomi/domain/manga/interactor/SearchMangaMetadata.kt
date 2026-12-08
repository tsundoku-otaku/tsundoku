package tachiyomi.domain.manga.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.manga.repository.MangaRepository

/**
 * Resolves favorite-manga matches for fields that are NOT kept in the in-memory library list
 * (author, artist, description). Keeping these out of memory saves two-to-three strings per
 * favorite on large libraries; matching streams the DB cursor on demand instead.
 *
 * Matching happens in Kotlin so it is Unicode case-insensitive and supports regex, with no
 * SQL LIKE wildcard/escaping concerns.
 */
@Inject
class SearchMangaMetadata(
    private val mangaRepository: MangaRepository,
) {

    data class MatchIds(
        val author: Set<Long> = emptySet(),
        val artist: Set<Long> = emptySet(),
        val description: Set<Long> = emptySet(),
        val altTitle: Set<Long> = emptySet(),
    )

    /**
     * @param term plain substring to match (ignored when [regex] is non-null).
     * @param regex optional compiled pattern; takes precedence over [term].
     */
    suspend fun await(
        term: String,
        regex: Regex?,
        searchAuthor: Boolean,
        searchArtist: Boolean,
        searchDescription: Boolean,
        searchAltTitle: Boolean = false,
    ): MatchIds {
        if (regex == null && term.isBlank()) return MatchIds()
        if (!searchAuthor && !searchArtist && !searchDescription && !searchAltTitle) return MatchIds()

        val predicate: (String) -> Boolean = if (regex != null) {
            { regex.containsMatchIn(it) }
        } else {
            { it.contains(term, ignoreCase = true) }
        }

        val matches = mangaRepository.findFavoriteIdsMatchingMetadata(
            matchAuthor = predicate.takeIf { searchAuthor },
            matchArtist = predicate.takeIf { searchArtist },
            matchDescription = predicate.takeIf { searchDescription },
            matchAltTitle = ({ titles: List<String> -> titles.any(predicate) }).takeIf { searchAltTitle },
        )
        return MatchIds(
            author = matches.author,
            artist = matches.artist,
            description = matches.description,
            altTitle = matches.altTitle,
        )
    }
}
