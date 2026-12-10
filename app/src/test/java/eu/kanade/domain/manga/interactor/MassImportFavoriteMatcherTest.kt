package eu.kanade.domain.manga.interactor

import eu.kanade.tachiyomi.source.online.HttpSource
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.source.service.SourceManager

private class MatcherHttpSource(
    override val name: String,
    override val lang: String,
    override val baseUrl: String,
) : HttpSource()

class MassImportFavoriteMatcherTest {

    private val source = MatcherHttpSource(name = "Fake", lang = "en", baseUrl = "https://example.com")
    private val stubSourceId = 99L

    private suspend fun matcher(favorites: Map<Long, List<Pair<Long, String>>>): (String) -> List<Long> {
        val sourceManager = mockk<SourceManager>(relaxed = true)
        coEvery { sourceManager.getAll() } returns listOf(source)
        coEvery { sourceManager.get(any()) } answers { if (firstArg<Long>() == source.id) source else null }
        return MassImport(
            sourceManager = sourceManager,
            networkToLocalManga = mockk(relaxed = true),
            mangaRepository = mockk(relaxed = true),
            sourcePreferences = mockk(relaxed = true),
            deeplinkResolverFactory = { mockk() },
            uninstalledSourceBaseUrls = { mapOf(stubSourceId to "https://www.stub.example.org") },
        ).favoriteMatcher(favorites)
    }

    @Test
    fun `installed source favorites match by path`() = runBlocking {
        val match = matcher(mapOf(source.id to listOf(1L to "/novel/a", 2L to "/novel/ab")))
        assertEquals(listOf(1L), match("https://www.example.com/novel/a/"))
        assertEquals(emptyList<Long>(), match("https://other.example.net/novel/a"))
    }

    @Test
    fun `uninstalled source favorites match by base url or stored host`() = runBlocking {
        val match = matcher(
            mapOf(
                stubSourceId to listOf(
                    1L to "/novel/a",
                    2L to "https://stored.example.net/novel/b",
                ),
            ),
        )
        assertEquals(listOf(1L), match("https://stub.example.org/novel/a"))
        assertEquals(listOf(2L), match("https://stored.example.net/novel/b"))
        assertEquals(emptyList<Long>(), match("https://example.com/novel/a"))
    }

    @Test
    fun `uninstalled source favorites match a stored query verbatim`() = runBlocking {
        val match = matcher(mapOf(stubSourceId to listOf(1L to "https://stored.example.net/book?tag=a//b")))
        assertEquals(listOf(1L), match("https://stored.example.net/book?tag=a//b"))
        assertEquals(emptyList<Long>(), match("https://stored.example.net/book?tag=a/b"))
    }
}
