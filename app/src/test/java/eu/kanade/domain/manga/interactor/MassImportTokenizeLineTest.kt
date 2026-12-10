package eu.kanade.domain.manga.interactor

import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import java.time.Duration

class MassImportTokenizeLineTest {

    @Test
    fun `keeps commas inside a url`() {
        val url = "https://example.com/wiki?title=Hello,_Hello_and_Hello"
        assertEquals(listOf(url), MassImport.tokenizeLine(url))
    }

    @Test
    fun `keeps trailing parenthesis`() {
        val url = "https://example.com/wiki?title=Some_Title_(Indonesia)"
        assertEquals(listOf(url), MassImport.tokenizeLine(url))
    }

    @Test
    fun `strips unbalanced trailing parenthesis and period`() {
        assertEquals(
            listOf("https://example.com/x", "https://example.com/wiki/A_(B)"),
            MassImport.urlTokens("(see https://example.com/x). Also (https://example.com/wiki/A_(B))."),
        )
    }

    @Test
    fun `strips angle brackets`() {
        assertEquals(listOf("https://example.com/x"), MassImport.urlTokens("<https://example.com/x>"))
    }

    @Test
    fun `splits comma and semicolon separated urls`() {
        assertEquals(
            listOf("https://a.example.com/x", "https://b.example.com/y", "https://c.example.com/z"),
            MassImport.tokenizeLine("https://a.example.com/x,https://b.example.com/y; https://c.example.com/z"),
        )
    }

    @Test
    fun `de-glues urls without separators`() {
        assertEquals(
            listOf("https://a.example.com/x", "https://b.example.com/y"),
            MassImport.tokenizeLine("https://a.example.com/xhttps://b.example.com/y"),
        )
    }

    @Test
    fun `strips bom from first line`() {
        assertEquals(
            listOf("https://a.example.com/x"),
            MassImport.tokenizeLine("\uFEFFhttps://a.example.com/x"),
        )
    }

    @Test
    fun `quoted csv row yields only the url`() {
        assertEquals(
            listOf("https://a.example.com/x"),
            MassImport.urlTokens("\"https://a.example.com/x\",\"Some, Title\",3"),
        )
    }

    @Test
    fun `csv row with title before url`() {
        assertEquals(
            listOf("https://a.example.com/x"),
            MassImport.urlTokens("Some Title,https://a.example.com/x"),
        )
    }

    @Test
    fun `csv header and non url columns are dropped`() {
        assertEquals(emptyList<String>(), MassImport.urlTokens("url,title,author"))
    }

    @Test
    fun `tokenizing already tokenized output is stable`() {
        val first = MassImport.urlTokens("\"https://a.example.com/x\",\"Title\"; https://b.example.com/y,")
        assertEquals(first, first.flatMap { MassImport.urlTokens(it) })
    }

    @Test
    fun `tab separated row yields only the url`() {
        assertEquals(
            listOf("https://a.example.com/x"),
            MassImport.urlTokens("Title	https://a.example.com/x	3"),
        )
    }

    @Test
    fun `uppercase scheme is lowercased`() {
        assertEquals(
            listOf("https://a.example.com/x", "http://b.example.com/y"),
            MassImport.urlTokens("HTTPS://a.example.com/x Http://b.example.com/y"),
        )
    }

    @Test
    fun `quoted url after another column is kept`() {
        assertEquals(
            listOf("https://a.example.com/x"),
            MassImport.urlTokens("\"Some Title\",\"https://a.example.com/x\""),
        )
    }

    @Test
    fun `unquoted csv row with url first drops later columns`() {
        assertEquals(
            listOf("https://a.example.com/x"),
            MassImport.urlTokens("https://a.example.com/x,Some Title,3"),
        )
    }

    @Test
    fun `json list keeps every url`() {
        assertEquals(
            listOf("https://a.example.com/x", "https://b.example.com/y"),
            MassImport.urlTokens("[\"https://a.example.com/x\", \"https://b.example.com/y\"]"),
        )
    }

    @Test
    fun `url glued to a quote or bracket is kept`() {
        assertEquals(
            listOf("https://a.example.com/x", "https://b.example.com/y"),
            MassImport.urlTokens("url:\"https://a.example.com/x\" see:<https://b.example.com/y>"),
        )
    }

    @Test
    fun `malformed scheme stays a non url token`() {
        assertEquals(listOf("htps://a.example.com/x"), MassImport.tokenizeLine("htps://a.example.com/x"))
    }

    @Test
    fun `single quoted url is unquoted`() {
        assertEquals(
            listOf("https://a.example.com/x"),
            MassImport.urlTokens("'https://a.example.com/x'"),
        )
    }

    @Test
    fun `apostrophe inside a single quoted url is kept`() {
        assertEquals(
            listOf("https://example.com/wiki/Author's_story"),
            MassImport.urlTokens("'https://example.com/wiki/Author's_story'"),
        )
        assertEquals(
            listOf("https://example.com/x"),
            MassImport.urlTokens("see 'https://example.com/x'. next"),
        )
    }

    @Test
    fun `apostrophe inside or ending an unquoted url is kept`() {
        assertEquals(
            listOf("https://a.example.com/wiki/Rock_'n'"),
            MassImport.urlTokens("https://a.example.com/wiki/Rock_'n'"),
        )
    }

    @Test
    fun `python style list drops trailing quote and bracket`() {
        assertEquals(
            listOf("https://a.example.com/1", "https://a.example.com/2"),
            MassImport.urlTokens("['https://a.example.com/1', 'https://a.example.com/2']"),
        )
    }

    @Test
    fun `trailing brace and bracket are stripped when unbalanced`() {
        assertEquals(listOf("https://a.example.com/x"), MassImport.urlTokens("{https://a.example.com/x}"))
        assertEquals(
            listOf("https://a.example.com/x?f[a]=1"),
            MassImport.urlTokens("https://a.example.com/x?f[a]=1"),
        )
    }

    @Test
    fun `comma inside query is kept`() {
        assertEquals(
            listOf("https://a.example.com/x?ids=12,34"),
            MassImport.urlTokens("https://a.example.com/x?ids=12,34"),
        )
        assertEquals(
            listOf("https://a.example.com/x?ids=12,34", "https://a.example.com/y"),
            MassImport.urlTokens("https://a.example.com/x?ids=12,34, https://a.example.com/y"),
        )
    }

    @Test
    fun `comma before space or scheme splits urls`() {
        assertEquals(
            listOf("https://a.example.com/1", "https://a.example.com/2"),
            MassImport.urlTokens("https://a.example.com/1,https://a.example.com/2"),
        )
        assertEquals(
            listOf("https://a.example.com/1?p=1", "https://a.example.com/2?p=2"),
            MassImport.urlTokens("https://a.example.com/1?p=1, https://a.example.com/2?p=2"),
        )
        assertEquals(
            listOf("https://a.example.com/1?p=1", "https://a.example.com/2"),
            MassImport.urlTokens("https://a.example.com/1?p=1,https://a.example.com/2"),
        )
    }

    @Test
    fun `sentence punctuation is kept on a url alone`() {
        assertEquals(listOf("https://a.example.com/what?!"), MassImport.urlTokens("https://a.example.com/what?!"))
        assertEquals(listOf("https://a.example.com/x."), MassImport.urlTokens("  https://a.example.com/x.  "))
        assertEquals(
            listOf("https://a.example.com/a!", "https://a.example.com/b:"),
            MassImport.urlTokens("https://a.example.com/a! https://a.example.com/b:"),
        )
    }

    @Test
    fun `sentence punctuation is stripped in prose`() {
        assertEquals(
            listOf("https://a.example.com/x", "https://a.example.com/y"),
            MassImport.urlTokens("Read https://a.example.com/x! Or https://a.example.com/y?"),
        )
        assertEquals(listOf("https://a.example.com/x"), MassImport.urlTokens("Visit \"https://a.example.com/x.\""))
    }

    @Test
    fun `sentence punctuation is kept in a quoted field`() {
        assertEquals(
            listOf("https://example.com/book?title=Hello!", "Title"),
            MassImport.tokenizeLine("\"https://example.com/book?title=Hello!\",\"Title\""),
        )
        assertEquals(
            listOf("https://example.com/book?title=Hello!"),
            MassImport.urlTokens("Title,'https://example.com/book?title=Hello!'"),
        )
        assertEquals(
            listOf("https://example.com/book?title=Hello!"),
            MassImport.urlTokens("[ \"https://example.com/book?title=Hello!\", \"Title\" ]"),
        )
        assertEquals(
            listOf("https://example.com/book?title=Hello!"),
            MassImport.urlTokens("{\"title\": \"Title\", \"url\": \"https://example.com/book?title=Hello!\" }"),
        )
    }

    @Test
    fun `many commas inside parentheses stay in the url`() {
        val url = "https://example.com/wiki/A_(" + "b,".repeat(5000) + "c)"
        assertEquals(listOf(url), MassImport.urlTokens(url))
    }

    @Test
    fun `trailing comma is always stripped`() {
        assertEquals(listOf("https://a.example.com/x"), MassImport.urlTokens("https://a.example.com/x,"))
    }

    @Test
    fun `unicode spaces end the url`() {
        for (space in listOf('\u00A0', '\u200B', '\u200C', '\u200D', '\u2060', '\uFEFF', '\u3000', '\u2009')) {
            assertEquals(
                listOf("https://a.example.com/x", "Title"),
                MassImport.tokenizeLine("https://a.example.com/x${space}Title"),
                "U+%04X".format(space.code),
            )
        }
    }

    @Test
    fun `scheme check is case insensitive and needs a host`() {
        assertEquals(true, MassImport.isHttpUrl("HTTP://a.example.com/x"))
        assertEquals(true, MassImport.isHttpUrl("Https://a.example.com"))
        assertEquals(false, MassImport.isHttpUrl("http://"))
        assertEquals(false, MassImport.isHttpUrl("HTTPS://"))
        assertEquals(false, MassImport.isHttpUrl("http:///x"))
        assertEquals(false, MassImport.isHttpUrl("ftp://a.example.com"))
    }

    @Test
    fun `bare scheme is not a url`() {
        assertEquals(emptyList<String>(), MassImport.urlTokens("http:// https://"))
        assertEquals(listOf("http://"), MassImport.tokenizeLine("http://"))
    }

    @Test
    fun `archive and redirect links stay whole`() {
        val archive = "https://web.archive.org/web/2020/https://a.example.com/x"
        assertEquals(listOf(archive), MassImport.urlTokens(archive))
        val redirect = "https://a.example.com/out?to=https://b.example.com/y&x=1"
        assertEquals(listOf(redirect), MassImport.urlTokens(redirect))
    }

    @Test
    fun `invalid token reasons`() {
        assertEquals("Missing http:// or https://", MassImport.invalidTokenReason("a.example.com/x"))
        assertEquals("Missing http:// or https://", MassImport.invalidTokenReason("www.example.com"))
        assertEquals("Not a valid URL", MassImport.invalidTokenReason("htps://a.example.com/x"))
        assertEquals("Not a valid URL", MassImport.invalidTokenReason("http://"))
        assertEquals(null, MassImport.invalidTokenReason("Title"))
        assertEquals(null, MassImport.invalidTokenReason("Vol.II"))
        assertEquals(null, MassImport.invalidTokenReason("3"))
    }

    @Test
    fun `schemeless entry is kept as a field for the invalid list`() {
        assertEquals(
            listOf("a.example.com/x", "https://a.example.com/y"),
            MassImport.tokenizeLine("a.example.com/x, https://a.example.com/y"),
        )
    }

    @Test
    fun `markdown link with url as text yields the url once`() {
        assertEquals(
            listOf("https://a.example.com/x", "https://a.example.com/x"),
            MassImport.urlTokens("[https://a.example.com/x](https://a.example.com/x)"),
        )
    }

    @Test
    fun `smart quotes and cjk punctuation end the url`() {
        assertEquals(
            listOf("https://a.example.com/x", "https://a.example.com/y"),
            MassImport.urlTokens("“https://a.example.com/x” and ‘https://a.example.com/y’"),
        )
        assertEquals(
            listOf("https://a.example.com/x", "https://a.example.com/y"),
            MassImport.urlTokens("看 https://a.example.com/x，和 https://a.example.com/y。"),
        )
    }

    @Test
    fun `backticks and pipes around a url are dropped`() {
        assertEquals(listOf("https://a.example.com/x"), MassImport.urlTokens("`https://a.example.com/x`"))
        assertEquals(
            listOf("https://a.example.com/x", "https://a.example.com/y"),
            MassImport.urlTokens("|https://a.example.com/x|Title|https://a.example.com/y|"),
        )
        assertEquals(
            listOf("https://a.example.com/css?family=A|B"),
            MassImport.urlTokens("https://a.example.com/css?family=A|B"),
        )
    }

    @Test
    fun `json escaped slashes are unescaped`() {
        assertEquals(
            listOf("https://a.example.com/x", "https://b.example.com/y"),
            MassImport.urlTokens("{\"u\":\"https:\\/\\/a.example.com\\/x\",\"v\":\"https:\\/\\/b.example.com\\/y\"}"),
        )
    }

    @Test
    fun `large pastes tokenize in linear time`() {
        val urls = (0 until 100_000).map { "https://a.example.com/n/$it" }
        val oneLine = urls.joinToString(",")
        val manyLines = urls.joinToString("\n") { "\"Some, Title\",$it,3" }
        assertTimeoutPreemptively(Duration.ofSeconds(20)) {
            assertEquals(urls, MassImport.urlTokens(oneLine))
            assertEquals(urls, manyLines.lineSequence().flatMap { MassImport.urlTokens(it) }.toList())
        }
    }

    @Test
    fun `parseUrls matches urlTokens and dedups`() {
        val massImport = MassImport(
            sourceManager = mockk(relaxed = true),
            networkToLocalManga = mockk(relaxed = true),
            mangaRepository = mockk(relaxed = true),
            sourcePreferences = mockk(relaxed = true),
            deeplinkResolverFactory = { mockk() },
            uninstalledSourceBaseUrls = { emptyMap() },
        )
        val text = "Title,https://a.example.com/x\nhttps://a.example.com/x/\nurl,title"
        assertEquals(listOf("https://a.example.com/x"), massImport.parseUrls(text))
    }

    @Test
    fun `query comma before a CSV column ends the url`() {
        assertEquals(
            listOf("https://example.com/book?id=5", "Title", "3"),
            MassImport.tokenizeLine("https://example.com/book?id=5,Title,3"),
        )
        assertEquals(
            listOf("https://example.com/b?id=5"),
            MassImport.urlTokens("https://example.com/b?id=5,My Book"),
        )
    }

    @Test
    fun `query comma is kept when another parameter follows`() {
        assertEquals(
            listOf("https://example.com/x?tags=a,b&page=2"),
            MassImport.urlTokens("https://example.com/x?tags=a,b&page=2"),
        )
    }

    @Test
    fun `query list values are kept`() {
        assertEquals(
            listOf("https://example.com/x?tags=action,romance"),
            MassImport.urlTokens("https://example.com/x?tags=action,romance"),
        )
        assertEquals(
            listOf("https://example.com/x?tags=action,romance,comedy"),
            MassImport.urlTokens("https://example.com/x?tags=action,romance,comedy see this"),
        )
        assertEquals(
            listOf("https://example.com/x?a=1;b=2"),
            MassImport.urlTokens("https://example.com/x?a=1;b=2"),
        )
    }

    @Test
    fun `semicolon and pipe rows end a query url`() {
        assertEquals(
            listOf("https://example.com/b?id=5"),
            MassImport.urlTokens("https://example.com/b?id=5;title;3"),
        )
        assertEquals(
            listOf("https://example.com/b?id=5"),
            MassImport.urlTokens("|https://example.com/b?id=5|Title|3|"),
        )
        assertEquals(
            listOf("https://example.com/b?tag=a"),
            MassImport.urlTokens("title,https://example.com/b?tag=a,author"),
        )
    }

    @Test
    fun `commas in a path are kept unless a column follows`() {
        assertEquals(
            listOf("https://example.com/novel/a,b"),
            MassImport.urlTokens("\"https://example.com/novel/a,b\""),
        )
        assertEquals(
            listOf("https://example.com/wiki/A_(B,C)", "https://example.com/wiki/Hello,_World"),
            MassImport.urlTokens("https://example.com/wiki/A_(B,C) https://example.com/wiki/Hello,_World"),
        )
        assertEquals(
            listOf("https://example.com/novel/a"),
            MassImport.urlTokens("https://example.com/novel/a,Some Title"),
        )
        assertEquals(
            listOf("https://example.com/novel/a"),
            MassImport.urlTokens("title,https://example.com/novel/a,author"),
        )
    }

    @Test
    fun `url pasted onto a path ending in a slash is split`() {
        assertEquals(
            listOf("https://a.example.com/x/", "https://b.example.com/y"),
            MassImport.urlTokens("https://a.example.com/x/https://b.example.com/y"),
        )
        val wayback = "https://web.archive.org/web/20200101000000id_/https://a.example.com/x"
        assertEquals(listOf(wayback), MassImport.urlTokens(wayback))
        val archive = "https://archive.ph/https://a.example.com/x"
        assertEquals(listOf(archive), MassImport.urlTokens(archive))
    }

    @Test
    fun `stored url matching needs the whole path and query`() {
        assertEquals(false, MassImport.storedUrlMatches("/book?id=5", "/book?id=7"))
        assertEquals(true, MassImport.storedUrlMatches("/book?id=5", "/book?id=5"))
        assertEquals(true, MassImport.storedUrlMatches("/novel/abc/", "https://example.com/novel/abc"))
        assertEquals(true, MassImport.storedUrlMatches("/novel/abc", "abc"))
        assertEquals(false, MassImport.storedUrlMatches("/novel/abc", "/novel/abcd"))
        assertEquals(false, MassImport.storedUrlMatches("/", "/novel/abc"))
        assertEquals(false, MassImport.storedUrlMatches("/read?path=x/abc", "abc"))
        assertEquals(false, MassImport.storedUrlMatches("/novel/abc?page=2", "/novel/abc"))
        assertEquals(true, MassImport.storedUrlMatches("/series/novel/abc?id=1", "/novel/abc?id=1"))
    }

    @Test
    fun `scheme glued to a word is not a url`() {
        assertEquals(listOf<String>(), MassImport.urlTokens("hhttps://example.com/book"))
        val token = MassImport.tokenizeLine("hhttps://example.com/book").single()
        assertEquals("Not a valid URL", MassImport.invalidTokenReason(token))
    }

    @Test
    fun `quoted url keeps a comma before a capital`() {
        assertEquals(
            listOf("https://example.com/wiki/A,B"),
            MassImport.urlTokens("\"https://example.com/wiki/A,B\",next"),
        )
    }

    @Test
    fun `csv row with url first ends at the next column`() {
        assertEquals(
            listOf("https://example.com/n/x", "12", "Title"),
            MassImport.tokenizeLine("https://example.com/n/x,12,Title"),
        )
        assertEquals(
            listOf("https://example.com/n/x", "title"),
            MassImport.tokenizeLine("https://example.com/n/x,title"),
        )
        assertEquals(
            listOf("https://example.com/novel/a"),
            MassImport.urlTokens("https://example.com/novel/a,b"),
        )
    }

    @Test
    fun `markdown emphasis around a url is stripped`() {
        assertEquals(listOf("https://example.com/x"), MassImport.urlTokens("**https://example.com/x**"))
        assertEquals(listOf("https://example.com/x"), MassImport.urlTokens("__https://example.com/x__"))
        assertEquals(listOf("https://example.com/x"), MassImport.urlTokens("*https://example.com/x*"))
        assertEquals(listOf("https://example.com/x"), MassImport.urlTokens("_https://example.com/x_"))
        assertEquals(listOf("https://example.com/x_"), MassImport.urlTokens("https://example.com/x_"))
    }

    @Test
    fun `stray trailing apostrophe is stripped`() {
        assertEquals(listOf("https://example.com/x"), MassImport.urlTokens("https://example.com/x',"))
        assertEquals(listOf("https://example.com/x"), MassImport.urlTokens("https://example.com/x'"))
    }

    @Test
    fun `unbalanced closer before punctuation is stripped on a url alone`() {
        assertEquals(listOf("https://example.com/x"), MassImport.urlTokens("https://example.com/x)."))
        assertEquals(listOf("https://example.com/x"), MassImport.urlTokens("https://example.com/x),"))
        assertEquals(listOf("https://example.com/wiki/A_(B)."), MassImport.urlTokens("https://example.com/wiki/A_(B)."))
    }

    @Test
    fun `http url needs a host`() {
        assertEquals(false, MassImport.isHttpUrl("https://:443/x"))
        assertEquals(true, MassImport.isHttpUrl("https://a.example.com:443/x"))
        assertEquals(true, MassImport.isHttpUrl("http://[::1]/x"))
    }

    @Test
    fun `closed quoted field stays one url`() {
        assertEquals(
            listOf("https://a.example.com/x?u=1,https://b.example.com/y"),
            MassImport.urlTokens("\"https://a.example.com/x?u=1,https://b.example.com/y\",\"Title\""),
        )
        assertEquals(
            listOf("https://example.com/book?tag=a,"),
            MassImport.urlTokens("\"https://example.com/book?tag=a,\",\"Title\""),
        )
    }

    @Test
    fun `slash before a scheme only nests on archive hosts`() {
        assertEquals(
            listOf("https://a.example.com/", "https://b.example.com/y"),
            MassImport.urlTokens("https://a.example.com/https://b.example.com/y"),
        )
        assertEquals(
            listOf("https://a.example.com/2020/", "https://b.example.com/y"),
            MassImport.urlTokens("https://a.example.com/2020/https://b.example.com/y"),
        )
    }

    @Test
    fun `parenthesized comma in a later csv column stays in the url`() {
        assertEquals(
            listOf("https://example.com/wiki/A_(B,C)"),
            MassImport.urlTokens("Title,https://example.com/wiki/A_(B,C),Author"),
        )
    }

    @Test
    fun `two absolute urls need the same path`() {
        assertEquals(false, MassImport.storedUrlMatches("https://example.com/serial/book", "https://example.com/book"))
        assertEquals(true, MassImport.storedUrlMatches("https://example.com/book/", "https://example.com/book"))
        assertEquals(true, MassImport.storedUrlMatches("https://example.com/serial/book", "/book"))
        assertEquals(
            false,
            MassImport.storedUrlMatches("/serial/book", "https://example.com/book", absoluteRequest = true),
        )
        assertEquals(true, MassImport.storedUrlMatches("/serial/book", "book", absoluteRequest = true))
    }
}
