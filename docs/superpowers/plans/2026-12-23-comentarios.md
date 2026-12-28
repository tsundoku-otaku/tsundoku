# Chapter Comments Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Show, and where the extension allows it post, a source's chapter comments inside the readers.

**Architecture:** Optional methods on `Source` return comment pages; `JsSource` maps them to plugin functions. A per-chapter pager asks the source first and falls back to parsing WordPress markup. The view model owns the state, one sheet renders it in both readers.

**Tech Stack:** Kotlin, Jsoup, OkHttp, Compose, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-12-23-comentarios-design.md`

## Global Constraints
- Extensions that do not know the new methods keep working.
- Comment HTML is sanitized before display.
- Comments load only when the sheet opens; cached in memory while the reader is open.

## Review Focus
- Closed comments or no comment markup: "no comments"/"unsupported", never an error (Task 2).
- Nested replies must not leak into the parent's text (Task 2).
- WordPress page links that loop back: each page is fetched once (Task 3).
- Changing chapter mid-load: results stay with their own chapter (Task 4).
- Failed post: the typed text is kept (Task 5).

### Task 1: Source contract
**Files:** Create `source-api/.../source/model/SComment.kt`, `CommentsPage.kt`; modify `Source.kt`, `consumer-proguard.pro`.
**Produces:** `SComment(id, author, content, avatarUrl, date, dateText, likes, isSpoiler, replies)`, `CommentsPage(comments, hasNextPage, canPost, loginUrl)`, `Source.getChapterComments(chapter, page)`, `Source.postChapterComment(chapter, text, parentId)`.
- [ ] Add models and defaults that throw `UnsupportedOperationException`; keep rules; compile; commit.

### Task 2: WordPress parser
**Files:** `app/.../data/comments/WordPressCommentsParser.kt` and test.
**Produces:** `WordPressCommentsParser.parse(document): Result?` with `comments` and `pageUrls`; null when the page has no comment markup.
- [ ] Failing tests (nesting, dates, no comments, no markup, pagination links), implement, pass, commit.

### Task 3: Pager and JS plugins
**Files:** `app/.../data/comments/ChapterCommentsPager.kt`, `jsplugin/source/JsCommentsParser.kt`, `JsSource.kt`, tests.
**Produces:** `ChapterCommentsPager(source, chapter, fetchDocument).loadNext(): CommentsPage`, throwing `CommentsUnsupportedException`.
- [ ] Failing tests (source first, fallback on unsupported and on `AbstractMethodError`, no page fetched twice, JS JSON complete/missing fields), implement, pass, commit.

### Task 4: Reader state
**Files:** `app/.../ui/reader/comments/ReaderComments.kt` and test; `ReaderViewModel.kt`.
**Produces:** `ReaderComments(scope, pagerFor)` with `state`, `open`, `loadMore`, `retry`, `post`.
- [ ] Failing tests (cache, chapter switch, error and retry, post refreshes, post failure), implement, pass, commit.

### Task 5: Sheet and buttons
**Files:** `presentation/reader/ChapterCommentsSheet.kt`, both bottom bars, `AppbarItemConfig.kt`, `ReaderActivity.kt`, base strings, `CHANGELOG.md`.
- [ ] Implement, run full unit tests and spotless, build the APK, commit.
