package eu.kanade.tachiyomi.ui.reader.viewer.text.shared

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class NovelChapterLinksTest {

    private val localHost = "local.example.invalid"

    private val webChapters = listOf("/novel/a/chapter-1", "/novel/a/chapter-2/", "/read?id=3")

    private fun findWeb(url: String) = NovelChapterLinks.find(
        url = url,
        localHost = localHost,
        chapters = webChapters,
        storedUrl = { it },
        webUrl = { "https://www.example.com$it" },
    )

    private fun findLocal(url: String, chapters: List<String>) = NovelChapterLinks.find(
        url = url,
        localHost = localHost,
        chapters = chapters,
        storedUrl = { it },
        webUrl = { null },
    )

    @Test
    fun `web link matches chapter ignoring scheme, www, trailing slash and fragment`() {
        findWeb("http://example.com/novel/a/chapter-1/#note") shouldBe "/novel/a/chapter-1"
        findWeb("https://www.example.com/novel/a/chapter-2") shouldBe "/novel/a/chapter-2/"
    }

    @Test
    fun `web link keeps the query`() {
        findWeb("https://example.com/read?id=3") shouldBe "/read?id=3"
        findWeb("https://example.com/read?id=4") shouldBe null
    }

    @Test
    fun `same host on another port does not match`() {
        findWeb("https://example.com:8443/novel/a/chapter-1") shouldBe null
        findWeb("https://example.com:443/novel/a/chapter-1") shouldBe "/novel/a/chapter-1"
    }

    @Test
    fun `other site does not match`() {
        findWeb("https://other.example.org/novel/a/chapter-1") shouldBe null
    }

    @Test
    fun `local link matches file in the novel folder`() {
        val chapters = listOf("My Novel/01 intro.html", "My Novel/02 next.md")
        findLocal("https://$localHost/02%20next.md#top", chapters) shouldBe "My Novel/02 next.md"
        findLocal("https://$localHost/missing.html", chapters) shouldBe null
    }

    @Test
    fun `local link on another port does not match`() {
        val chapters = listOf("My Novel/02 next.md")
        findLocal("https://$localHost:8443/02%20next.md", chapters) shouldBe null
        findLocal("https://$localHost:443/02%20next.md", chapters) shouldBe "My Novel/02 next.md"
    }

    @Test
    fun `local link matches a file whose folder name holds a hash`() {
        val chapters = listOf("Rank #1/01.html", "Rank #1/02.html")
        findLocal("https://$localHost/02.html", chapters) shouldBe "Rank #1/02.html"
    }

    @Test
    fun `local link never matches an epub chapter`() {
        val chapters = listOf("My Novel/book.epub#Text/ch1.xhtml")
        findLocal("https://$localHost/ch1.xhtml", chapters) shouldBe null
    }

    @Test
    fun `local link prefers the full relative path over the last segment`() {
        val chapters = listOf("a/index.html", "b/index.html")
        findLocal("https://$localHost/b/index.html", chapters) shouldBe "b/index.html"
        findLocal("https://$localHost/a/index.html", chapters) shouldBe "a/index.html"
    }
}
