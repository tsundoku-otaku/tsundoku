# Changelog

All notable changes to this project will be documented in this file.

The format is a modified version of [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).
- `Added` - for new features.
- `Changed ` - for changes in existing functionality.
- `Improved` - for enhancement or optimization in existing functionality.
- `Removed` - for now removed features.
- `Fixed` - for any bug fixes.
- `Other` - for technical stuff.

## [Unreleased]

## [v0.21.3] - 2026-10-26
### Added
- Add a Time Format setting to customize how times are displayed ([@MajorTanya](https://github.com/MajorTanya)) ([#4118](https://github.com/mihonapp/mihon/pull/4118))

### Changed
- Update the sources with the most entries first during library updates ([@AntsyLich](https://github.com/AntsyLich)) ([`b8070cd`](https://github.com/mihonapp/mihon/commit/b8070cd))

### Improved
- Create and restore backups faster and with less memory ([@NGB-Was-Taken](https://github.com/NGB-Was-Taken), [@AntsyLich](https://github.com/AntsyLich)) ([`771ba33`](https://github.com/mihonapp/mihon/commit/771ba33))
  - Read backups faster before restoring, and decode each entry only once while restoring ([@AntsyLich](https://github.com/AntsyLich)) ([`3ed83a8`](https://github.com/mihonapp/mihon/commit/3ed83a8))

### Removed
- Remove the "Split tall images" download setting ([@AntsyLich](https://github.com/AntsyLich)) ([`8b9faa3`](https://github.com/mihonapp/mihon/commit/8b9faa3))

### Fixed
- Fixed WebView crashing for sources that set an Origin header ([@AntsyLich](https://github.com/AntsyLich)) ([`5f63c98`](https://github.com/mihonapp/mihon/commit/5f63c98))
- Fixed WebView sending source headers to other sites ([@AntsyLich](https://github.com/AntsyLich)) ([`a01867d`](https://github.com/mihonapp/mihon/commit/a01867d))
- Fixed downloads not showing for entries of a source sharing its name with another source ([@AntsyLich](https://github.com/AntsyLich)) ([`deeb9b2`](https://github.com/mihonapp/mihon/commit/deeb9b2))
- Fixed covers reloading when removing an entry from the library ([@AntsyLich](https://github.com/AntsyLich)) ([`a424282`](https://github.com/mihonapp/mihon/commit/a424282))
- Fixed the More tab icon pausing and then bouncing back when leaving the tab ([@AntsyLich](https://github.com/AntsyLich)) ([`2ca6961`](https://github.com/mihonapp/mihon/commit/2ca6961))
- Fixed Shizuku extension installer being unavailable with Sui ([@AntsyLich](https://github.com/AntsyLich)) ([`bd2ada2`](https://github.com/mihonapp/mihon/commit/bd2ada2))

## [v0.21.2] - 2026-10-13
### Fixed
- Fix long floating point numbers showing up in Comick progress ([@MajorTanya](https://github.com/MajorTanya)) ([#4090](https://github.com/mihonapp/mihon/pull/4090))
- Fixed updating from v0.20.x failing when the database had duplicate history or tracking entries, or damaged indexes ([@AntsyLich](https://github.com/AntsyLich)) ([`ea2b73a`](https://github.com/mihonapp/mihon/commit/ea2b73a))
- Fixed a crash when a back gesture was still in progress as the reader or a dialog closed ([@AntsyLich](https://github.com/AntsyLich)) ([`43de88c`](https://github.com/mihonapp/mihon/commit/43de88c))
- Fixed Kitsu login and other requests that send data failing with "Failed to bypass Cloudflare" ([@AntsyLich](https://github.com/AntsyLich)) ([`7ae858e`](https://github.com/mihonapp/mihon/commit/7ae858e))
- Fixed tracker start date being off by a day when adding tracking to an entry with read history in some timezones ([@hazptr](https://github.com/hazptr)) ([#4049](https://github.com/mihonapp/mihon/pull/4049))
- Fixed the paged reader crashing when moving to another chapter after a wide page of a neighbouring chapter was split ([@AntsyLich](https://github.com/AntsyLich)) ([`3156b4a`](https://github.com/mihonapp/mihon/commit/3156b4a))
- Fixed a crash when opening the filters of a source with an invalid filter ([@AntsyLich](https://github.com/AntsyLich)) ([`c9e1b6e`](https://github.com/mihonapp/mihon/commit/c9e1b6e))
- Fixed a crash when installing an extension on a device where the system installer can't ask for confirmation ([@AntsyLich](https://github.com/AntsyLich)) ([`2df48e1`](https://github.com/mihonapp/mihon/commit/2df48e1))
- Fixed a crash when tapping in the long strip reader as it closed ([@AntsyLich](https://github.com/AntsyLich)) ([`c371d63`](https://github.com/mihonapp/mihon/commit/c371d63))
- Fixed chapters downloaded before v0.21.0 showing as not downloaded when their name started with a space or dot, was long, or had a non-ASCII scanlator ([@AntsyLich](https://github.com/AntsyLich)) ([`f0f1e4d`](https://github.com/mihonapp/mihon/commit/f0f1e4d))
- Fixed slowdowns and running out of memory when many requests to a site hit a Cloudflare challenge at once ([@tigeryu8900](https://github.com/tigeryu8900), [@AntsyLich](https://github.com/AntsyLich)) ([`5a5ff22`](https://github.com/mihonapp/mihon/commit/5a5ff22))

## [v0.21.1] - 2026-10-12
### Fixed
- Fixed refreshing chapters failing with the app language set to Arabic or another language with its own digits ([@AntsyLich](https://github.com/AntsyLich)) ([`8457fb9`](https://github.com/mihonapp/mihon/commit/8457fb9))
- Fixed a crash on launch on some Samsung devices running Android 9 to 11 ([@AntsyLich](https://github.com/AntsyLich)) ([`abb126a`](https://github.com/mihonapp/mihon/commit/abb126a))
- Fixed the start and resume button going under the taskbar on tablets ([@AntsyLich](https://github.com/AntsyLich)) ([`c279291`](https://github.com/mihonapp/mihon/commit/c279291))
- Fixed a crash when updating an extension while others were installing ([@AntsyLich](https://github.com/AntsyLich)) ([`07b9fb6`](https://github.com/mihonapp/mihon/commit/07b9fb6))
- Fixed library entries without a date added getting their last update time as date added when updating from v0.20.x ([@AntsyLich](https://github.com/AntsyLich)) ([`6dffca1`](https://github.com/mihonapp/mihon/commit/6dffca1))
- Fixed the app closing when WebView's page process crashed ([@AntsyLich](https://github.com/AntsyLich)) ([`649fc83`](https://github.com/mihonapp/mihon/commit/649fc83))
- Fixed installing or updating an extension sometimes cancelling the install of another one ([@AntsyLich](https://github.com/AntsyLich)) ([`ae749bb`](https://github.com/mihonapp/mihon/commit/ae749bb))
- Fixed updating from v0.20.x taking up to hours on libraries with many duplicate entries ([@AntsyLich](https://github.com/AntsyLich)) ([`a999e49`](https://github.com/mihonapp/mihon/commit/a999e49))
- Fixed the app staying on the updating screen for good when updating its data failed, it now shows what went wrong, and updating failing on leftover data of deleted entries ([@AntsyLich](https://github.com/AntsyLich)) ([`9dbb714`](https://github.com/mihonapp/mihon/commit/9dbb714))
- Fixed library updates ignoring the smart update restrictions for entries whose details were never fetched ([@AntsyLich](https://github.com/AntsyLich)) ([`010ac71`](https://github.com/mihonapp/mihon/commit/010ac71))
- Fixed resuming a chapter sometimes opening the next chapter partway through, and saving progress to it, in the right to left reader ([@AntsyLich](https://github.com/AntsyLich)) ([`51b61a3`](https://github.com/mihonapp/mihon/commit/51b61a3))

## [v0.21.0] - 2026-10-12
### Added
- Add find in chapter to the novel reader [@prabinpanta0](https://github.com/prabinpanta0)
- Add dictionary to context menu [@wasu-code](https://github.com/wasu-code) [#473](https://github.com/tsundoku-otaku/tsundoku/pull/473)
- Filter presets can save the search text [@mrissaoussama](https://github.com/mrissaoussama) [#448](https://github.com/tsundoku-otaku/tsundoku/pull/448)
- Change a category's content type [@mrissaoussama](https://github.com/mrissaoussama) [#465](https://github.com/tsundoku-otaku/tsundoku/pull/465)
- Play the read-aloud audio of local EPUB 3 books in the novel reader and keep it on EPUB export [@mrissaoussama](https://github.com/mrissaoussama) [#491](https://github.com/tsundoku-otaku/tsundoku/pull/491)
- Expose app theme colors to novel reader snippets as `--td-app-*` CSS variables [@mrissaoussama](https://github.com/mrissaoussama) [#508](https://github.com/tsundoku-otaku/tsundoku/pull/508)
- Drag the read-from-here button to start TTS at any point [@mrissaoussama](https://github.com/mrissaoussama) [#492](https://github.com/tsundoku-otaku/tsundoku/pull/492)
- Optional setting to drop dead pooled connections sooner [@mrissaoussama](https://github.com/mrissaoussama) [#489](https://github.com/tsundoku-otaku/tsundoku/pull/489)
- Search box in long browse filter groups [@mrissaoussama](https://github.com/mrissaoussama) [#487](https://github.com/tsundoku-otaku/tsundoku/pull/487)
- Links to the novel's own chapters open in the reader instead of the browser [@mrissaoussama](https://github.com/mrissaoussama) [#522](https://github.com/tsundoku-otaku/tsundoku/pull/522)
- `Tsundoku.storage` lets WebView reader snippets save values and files [@mrissaoussama](https://github.com/mrissaoussama) [#521](https://github.com/tsundoku-otaku/tsundoku/pull/521)
- Choose how far one volume key press scrolls in the novel reader [@mrissaoussama](https://github.com/mrissaoussama) [#519](https://github.com/tsundoku-otaku/tsundoku/pull/519)
- Progress slider mode in novel reader settings and an option to hide the WebView scrollbar [@mrissaoussama](https://github.com/mrissaoussama) [#518](https://github.com/tsundoku-otaku/tsundoku/pull/518)
- Categories for novel reader find & replace rules and CSS/JS snippets [@mrissaoussama](https://github.com/mrissaoussama) [#516](https://github.com/tsundoku-otaku/tsundoku/pull/516)


### Changed
- Novel reader ids, classes, attributes and CSS variables now all use the `td-` prefix (`tsundoku-chapter` is now `td-chapter`) [@mrissaoussama](https://github.com/mrissaoussama) [#508](https://github.com/tsundoku-otaku/tsundoku/pull/508)
- Increase chapter title marquee scroll speed [@mrissaoussama](https://github.com/mrissaoussama) [#472](https://github.com/tsundoku-otaku/tsundoku/pull/472)
- Mangascreen scroll to top/current/bottom buttons have option to move into/out of overflow menu [@mrissaoussama](https://github.com/mrissaoussama) [#457](https://github.com/tsundoku-otaku/tsundoku/pull/457)
- Chapters without a name show "Chapter N" [@mrissaoussama](https://github.com/mrissaoussama) [#486](https://github.com/tsundoku-otaku/tsundoku/pull/486)
- Novel reader number settings use steppers with the same limits in the reader and in settings, and accept typed values [@mrissaoussama](https://github.com/mrissaoussama) [#517](https://github.com/tsundoku-otaku/tsundoku/pull/517)
- Novel reader settings reopen on the last used tab [@mrissaoussama](https://github.com/mrissaoussama) [#515](https://github.com/tsundoku-otaku/tsundoku/pull/515)

### Removed
- Normalize manga URLs and Remove duplicate URL entries maintenance actions [@mrissaoussama](https://github.com/mrissaoussama) [#507](https://github.com/tsundoku-otaku/tsundoku/pull/507)

### Fixed
- Browse keeps source URLs as returned instead of dropping the trailing slash [@mrissaoussama](https://github.com/mrissaoussama) [#507](https://github.com/tsundoku-otaku/tsundoku/pull/507)
- Filter chips no longer start a duplicate scan before Start Analysis [@mrissaoussama](https://github.com/mrissaoussama) [#497](https://github.com/tsundoku-otaku/tsundoku/pull/497)
- Reader status bar respects system clock 24h setting [@Rojikku](https://github.com/Rojikku) [#483](https://github.com/tsundoku-otaku/tsundoku/pull/483)
- Route headset media to TTS session [@mrissaoussama](https://github.com/mrissaoussama) [#466](https://github.com/tsundoku-otaku/tsundoku/pull/466)
- Keeps ource memo on mangas returned by insertNetworkManga [@mrissaoussama](https://github.com/mrissaoussama) [#440](https://github.com/tsundoku-otaku/tsundoku/pull/440)
- Share one paragraph split between TTS chunking, highlight and viewport lookup [@mrissaoussama](https://github.com/mrissaoussama) [#471](https://github.com/tsundoku-otaku/tsundoku/pull/471)
- Retry and edit on a failed WebView chapter [@mrissaoussama](https://github.com/mrissaoussama) [#455](https://github.com/tsundoku-otaku/tsundoku/pull/455)
- Filter presets restore by filter name when a source changes its filters [@mrissaoussama](https://github.com/mrissaoussama) [#463](https://github.com/tsundoku-otaku/tsundoku/pull/463)
- WebView TTS not prefetching the next chapter while the screen is off [@mrissaoussama](https://github.com/mrissaoussama) [#450](https://github.com/tsundoku-otaku/tsundoku/pull/450)
- Slow regex replacement rules no longer freeze chapter loading [@mrissaoussama](https://github.com/mrissaoussama) [#452](https://github.com/tsundoku-otaku/tsundoku/pull/452)
- Cancelled local novel page no longer stays stuck loading [@mrissaoussama](https://github.com/mrissaoussama) [#453](https://github.com/tsundoku-otaku/tsundoku/pull/453)
- Forced retranslate resumes from its partial result [@mrissaoussama](https://github.com/mrissaoussama) [#456](https://github.com/tsundoku-otaku/tsundoku/pull/456)
- TTS no longer replays the finished chapter while the next one renders [@mrissaoussama](https://github.com/mrissaoussama) [#458](https://github.com/tsundoku-otaku/tsundoku/pull/458)
- Novel reader theme colors match across text, WebView and paged modes [@mrissaoussama](https://github.com/mrissaoussama) [#470](https://github.com/tsundoku-otaku/tsundoku/pull/470)
- Duplicate bulk actions keep failed entries selected and ignore stale scans [@mrissaoussama](https://github.com/mrissaoussama) [#498](https://github.com/tsundoku-otaku/tsundoku/pull/498)
- Duplicate detection banners explain which hidden entries bulk actions skip [@mrissaoussama](https://github.com/mrissaoussama) [#499](https://github.com/tsundoku-otaku/tsundoku/pull/499)
- Mass import keeps commas and parentheses inside pasted URLs [@mrissaoussama](https://github.com/mrissaoussama) [#449](https://github.com/tsundoku-otaku/tsundoku/pull/449)
- Plugin browse errors show an error instead of an empty page [@mrissaoussama](https://github.com/mrissaoussama) [#501](https://github.com/tsundoku-otaku/tsundoku/pull/501)
- Reader selection toolbar shows in immersive fullscreen [@mrissaoussama](https://github.com/mrissaoussama) [#503](https://github.com/tsundoku-otaku/tsundoku/pull/503)
- Custom sources work with multi-language extensions, chapter list pagination and the setup wizard [@mrissaoussama](https://github.com/mrissaoussama) [#468](https://github.com/tsundoku-otaku/tsundoku/pull/468)
- Duplicate detection preselects categories for uncategorized entries [@mrissaoussama](https://github.com/mrissaoussama) [#500](https://github.com/tsundoku-otaku/tsundoku/pull/500)
- Fix duplicate app folders created by concurrent storage lookups [@mrissaoussama](https://github.com/mrissaoussama) [#504](https://github.com/tsundoku-otaku/tsundoku/pull/504)
- WebView reader images load through the app's network client and are cached on disk [@mrissaoussama](https://github.com/mrissaoussama) [#520](https://github.com/tsundoku-otaku/tsundoku/pull/520)
- EPUB 3 books with a landmarks nav before the toc nav get their table of contents [@mrissaoussama](https://github.com/mrissaoussama) [#514](https://github.com/tsundoku-otaku/tsundoku/pull/514)

### Other
- Add link to Mihon [@mrissaoussama](https://github.com/mrissaoussama) [#442](https://github.com/tsundoku-otaku/tsundoku/pull/442)
- Chapter search and word count share one HTML scanner [@mrissaoussama](https://github.com/mrissaoussama) [#464](https://github.com/tsundoku-otaku/tsundoku/pull/464)
- Novel WebView reader serves its own URLs (custom font, local chapter origin) under the reserved `tsundoku.invalid` domain [@mrissaoussama](https://github.com/mrissaoussama) [#513](https://github.com/tsundoku-otaku/tsundoku/pull/513)


### Added
- Set categories for selected duplicates from the duplicates dialog, duplicate limit raised to 30 [@mrissaoussama](https://github.com/mrissaoussama) [#467](https://github.com/tsundoku-otaku/tsundoku/pull/467)

### Fixed
- Local novel translate no longer waits on downloads, download actions hidden for local novels, bulk translate queueing fixed [@mrissaoussama](https://github.com/mrissaoussama) [#474](https://github.com/tsundoku-otaku/tsundoku/pull/474)

### Improved
- Word density tiers every 500 words with no upper cap, faster word count [@mrissaoussama](https://github.com/mrissaoussama) [#461](https://github.com/tsundoku-otaku/tsundoku/pull/461)
- Rebuild experimental paged library for large libraries [@mrissaoussama](https://github.com/mrissaoussama) [#436](https://github.com/tsundoku-otaku/tsundoku/pull/436)
- Download index is no longer rescanned on every app start [@mrissaoussama](https://github.com/mrissaoussama) [#469](https://github.com/tsundoku-otaku/tsundoku/pull/469)

### Added
- Option to hide the chapter separator in novel infinite scroll [@mrissaoussama](https://github.com/mrissaoussama) [#460](https://github.com/tsundoku-otaku/tsundoku/pull/460)

### Fixed
- Textview reader scroll getting stuck after a chapter switch [@mrissaoussama](https://github.com/mrissaoussama) [#459](https://github.com/tsundoku-otaku/tsundoku/pull/459)

### Improved
- Faster parallel chapter text search with chapter range, expandable results and jump to match [@mrissaoussama](https://github.com/mrissaoussama) [#462](https://github.com/tsundoku-otaku/tsundoku/pull/462)

### Fixed
- Lazy images not loading in the WebView reader, inline script handlers stripped when scripts are removed [@mrissaoussama](https://github.com/mrissaoussama) [#454](https://github.com/tsundoku-otaku/tsundoku/pull/454)

### Fixed
- Translation API keys and headers kept out of backups unless sensitive settings are included [@mrissaoussama](https://github.com/mrissaoussama) [#451](https://github.com/tsundoku-otaku/tsundoku/pull/451)

### Fixed
- Paged mode bleeding into the next column or breaking mid-line [@mrissaoussama](https://github.com/mrissaoussama) [#447](https://github.com/tsundoku-otaku/tsundoku/pull/447)

### Added
- WebView reader scrolls to in-chapter #anchor links, including paged mode [@mrissaoussama](https://github.com/mrissaoussama) [#446](https://github.com/tsundoku-otaku/tsundoku/pull/446)

### Fixed
- Corrupted cached WebView images from cancelled prefetches [@mrissaoussama](https://github.com/mrissaoussama) [#445](https://github.com/tsundoku-otaku/tsundoku/pull/445)

### Added
- Novel-only search intent so novel extensions open novel global search [@mrissaoussama](https://github.com/mrissaoussama) [#443](https://github.com/tsundoku-otaku/tsundoku/pull/443)

### Improved
- LNReader backup restore streams one novel at a time to reduce memory use [@mrissaoussama](https://github.com/mrissaoussama) [#438](https://github.com/tsundoku-otaku/tsundoku/pull/438)

## [v0.3.4] - 2026-10-16
### Added
- Webview paged reader [@mrissaoussama](https://github.com/mrissaoussama) [#420](https://github.com/tsundoku-otaku/tsundoku/pull/420)
- Search text (optionally regex) across all downloaded chapters of an entry [@RibatTRW](https://github.com/RibatTRW) [#433](https://github.com/tsundoku-otaku/tsundoku/issues/433)
- Word count and word density indicator for downloaded novel chapters [@RibatTRW](https://github.com/RibatTRW) [#434](https://github.com/tsundoku-otaku/tsundoku/pull/434)


### Improved
- Fix monocolor icons/themed icons [@Rojikku](https://github.com/Rojikku) [#435](https://github.com/tsundoku-otaku/tsundoku/pull/435)
- TTS media notification for pause/resume with headset buttons. Old notification available in advanced settings. [@mrissaoussama](https://github.com/mrissaoussama) [#421](https://github.com/tsundoku-otaku/tsundoku/pull/421)

### Fixed
- Fix "Update all" doing nothing on the novel extensions screen when JS plugin updates are pending [@RibatTRW](https://github.com/RibatTRW) [#431](https://github.com/tsundoku-otaku/tsundoku/pull/431)
- EPUB parser no longer includes novel title in chapter title [@mrissaoussama](https://github.com/mrissaoussama) [#422](https://github.com/tsundoku-otaku/tsundoku/pull/422)
- Fix extension restoring from cold state [@mrissaoussama](https://github.com/mrissaoussama) [#422](https://github.com/tsundoku-otaku/tsundoku/pull/422)
- Fix manga custom metadata reset on refresh [@mrissaoussama](https://github.com/mrissaoussama) [#423](https://github.com/tsundoku-otaku/tsundoku/pull/423)
- Font family selector dialog is now scrollable and long font names no longer squash the setting label [#427](https://github.com/tsundoku-otaku/tsundoku/issues/427)
- Fix novel reader crash when opening a chapter on Android 8.0/8.1 [@RibatTRW](https://github.com/RibatTRW) [#432](https://github.com/tsundoku-otaku/tsundoku/pull/432)
- Experimental library paging keeps a stable sort order while scrolling, and categories whose loaded page is fully filtered out keep loading instead of showing empty [@mrissaoussama](https://github.com/mrissaoussama) [#436](https://github.com/tsundoku-otaku/tsundoku/pull/436)
- Custom update interval library filter no longer hides every entry in paged mode [@mrissaoussama](https://github.com/mrissaoussama) [#436](https://github.com/tsundoku-otaku/tsundoku/pull/436)
- Novel update groups show the chapter count of the latest update only [@mrissaoussama](https://github.com/mrissaoussama) [#436](https://github.com/tsundoku-otaku/tsundoku/pull/436)


## [v0.3.3] - 2026-08-30
### Improved
- Massimport deeplink support [@mrissaoussama](https://github.com/mrissaoussama) [#409](https://github.com/tsundoku-otaku/tsundoku/pull/409)
- Add option to clear only error-free completed massimport batches [@mrissaoussama](https://github.com/mrissaoussama) [#402](https://github.com/tsundoku-otaku/tsundoku/pull/402)
- Add multiline LLM prompt editor, and reset option to all LLM options [@mrissaoussama](https://github.com/mrissaoussama) [#411](https://github.com/tsundoku-otaku/tsundoku/pull/411)
- Add more options for tap zones, adjustable heights ; fix autosplit [@mrissaoussama](https://github.com/mrissaoussama) [#413](https://github.com/tsundoku-otaku/tsundoku/pull/413)


### Fixed
- Route novel-extension deeplinks to novel global search [@mrissaoussama](https://github.com/mrissaoussama) [#417](https://github.com/tsundoku-otaku/tsundoku/pull/417)
- Library sort by last read now updates after reading [@mrissaoussama](https://github.com/mrissaoussama) [#400](https://github.com/tsundoku-otaku/tsundoku/pull/400)
- Update QuickJS [@mrissaoussama](https://github.com/mrissaoussama) [#414](https://github.com/tsundoku-otaku/tsundoku/pull/414)
- Double-tapping browse now does novel search if manga UI hidden [@mrissaoussama](https://github.com/mrissaoussama) [#401](https://github.com/tsundoku-otaku/tsundoku/pull/401)
- Clarified UI text on text-selectable option [@mrissaoussama](https://github.com/mrissaoussama) [#403](https://github.com/tsundoku-otaku/tsundoku/pull/403)
- Fix novel theme preference showing null [@mrissaoussama](https://github.com/mrissaoussama) [#404](https://github.com/tsundoku-otaku/tsundoku/pull/404)
- Fix TTS highlight outline getting clipped in WebView reader [@mrissaoussama](https://github.com/mrissaoussama) [#406](https://github.com/tsundoku-otaku/tsundoku/pull/406)
- Globally throttle notification updates for massimport across batches [@mrissaoussama](https://github.com/mrissaoussama) [#407](https://github.com/tsundoku-otaku/tsundoku/pull/407)
- Fix JS result unescaping misreading obfuscated backslashes as escapes [@mrissaoussama](https://github.com/mrissaoussama) [#405](https://github.com/tsundoku-otaku/tsundoku/pull/405)
- Fix chapter/manga memo column getting droped on download/batch fetch [@mrissaoussama](https://github.com/mrissaoussama) [#412](https://github.com/tsundoku-otaku/tsundoku/pull/412)
- Fix Sourcetracker not working on release builds [@mrissaoussama](https://github.com/mrissaoussama) [#426](https://github.com/tsundoku-otaku/tsundoku/pull/426)
## [v0.3.2] - 2026-08-21
### Improved
- Support tsundoku:// extension stores [@Rojikku](https://github.com/Rojikku) [#397](https://github.com/tsundoku-otaku/tsundoku/pull/397)

### Fixed
- Crash fixes: Theme fallback, incompatible extensions [@Rojikku](https://github.com/Rojikku) [#398](https://github.com/tsundoku-otaku/tsundoku/pull/398)
- Duplicate scan total groups cap OOM [@mrissaoussama](https://github.com/mrissaoussama) [#396](https://github.com/tsundoku-otaku/tsundoku/pull/396)

## [v0.3.1] - 2026-08-14
### Improved
- Novel Extension Repo > Extension Store + Related fixes [@Rojikku](https://github.com/Rojikku) [#391](https://github.com/tsundoku-otaku/tsundoku/pull/391)
- Import Stub isNovel improvements, fix last_read backup restore error, change quick + migrate to durable background jobs [@Rojikku](https://github.com/Rojikku) [#392](https://github.com/tsundoku-otaku/tsundoku/pull/392)
- Handle picture/source/video/audio tags in text view [@mrissaoussama](https://github.com/mrissaoussama) [#381](https://github.com/tsundoku-otaku/tsundoku/pull/381)
- avoid list copies during backup restore [@mrissaoussama](https://github.com/mrissaoussama) [#389](https://github.com/tsundoku-otaku/tsundoku/pull/389)
- Improve UI filter panel with scroll, apply library filters [@mrissaoussama](https://github.com/mrissaoussama) [#382](https://github.com/tsundoku-otaku/tsundoku/pull/382)
- Asset-rewrite logic uses relative paths for chapter embedder/local novels [@mrissaoussama](https://github.com/mrissaoussama) [#385](https://github.com/tsundoku-otaku/tsundoku/pull/385)
- Add blank title/URL filter and category dialog to duplicate detection - #393 [@mrissaoussama](https://github.com/mrissaoussama) [#393](https://github.com/tsundoku-otaku/tsundoku/pull/393)

### Fixed
- Prevent crash with setting search on duplicate key [@mrissaoussama](https://github.com/mrissaoussama) [#383](https://github.com/tsundoku-otaku/tsundoku/pull/383)
- Fix importing new LNreader backups, all novels in DB come favorited [@mrissaoussama](https://github.com/mrissaoussama) [#388](https://github.com/tsundoku-otaku/tsundoku/pull/388)
- Scope leading-slash normalization [@mrissaoussama](https://github.com/mrissaoussama) [#384](https://github.com/tsundoku-otaku/tsundoku/pull/384)
- Recover .js plugin files renamed by SAF mimetype guessing [@mrissaoussama](https://github.com/mrissaoussama) [#387](https://github.com/tsundoku-otaku/tsundoku/pull/387)
- Fix download-ahead gate bypassed for novels [@mrissaoussama](https://github.com/mrissaoussama) [#394](https://github.com/tsundoku-otaku/tsundoku/pull/394)

### Other
- Merged v0.20.4 from Mihon [@Rojikku](https://github.com/Rojikku) [#380](https://github.com/tsundoku-otaku/tsundoku/pull/380)

## [v0.3.0] - 2026-08-07
### Added
- Add advanced preference to prevent entries metadata from being overwritten [@mrissaoussama](https://github.com/mrissaoussama) [#271](https://github.com/tsundoku-otaku/tsundoku/pull/271)
- Library pagination (experimental) [@mrissaoussama](https://github.com/mrissaoussama) [#283](https://github.com/tsundoku-otaku/tsundoku/pull/283)
- Option for tag normalization during entry updates [@mrissaoussama](https://github.com/mrissaoussama) [#287](https://github.com/tsundoku-otaku/tsundoku/pull/287)
- Reader Status Bar [@Rojikku](https://github.com/Rojikku) [#302](https://github.com/tsundoku-otaku/tsundoku/pull/302)
- RateLimiting revamp + backend [@Rojikku](https://github.com/Rojikku) [#329](https://github.com/tsundoku-otaku/tsundoku/pull/329)
- Source Groups [@MarcosLorCar](https://github.com/MarcosLorCar) [#378](https://github.com/tsundoku-otaku/tsundoku/pull/378)


### Changed
- Adjust vertical progress bar dimensions; remove percent [@mrissaoussama](https://github.com/mrissaoussama) [#319](https://github.com/tsundoku-otaku/tsundoku/pull/319)


### Improved
- Reader Lifecycle and UX fixes [@mrissaoussama](https://github.com/mrissaoussama) [#338](https://github.com/tsundoku-otaku/tsundoku/pull/338)
- Default offshoot URLs to throttle, better match baseURL [@Rojikku](https://github.com/Rojikku) [#373](https://github.com/tsundoku-otaku/tsundoku/pull/373)
- Save URLs with failed import (no matching source) to a txt during mass import, instead of losing them [@mrissaoussama](https://github.com/mrissaoussama) [#367](https://github.com/tsundoku-otaku/tsundoku/pull/367)
- Better batch dl delete, refresh entry categories and updates tab [@mrissaoussama](https://github.com/mrissaoussama) [#358](https://github.com/tsundoku-otaku/tsundoku/pull/358)
- Custom Source Overhaul [@mrissaoussama](https://github.com/mrissaoussama) [#273](https://github.com/tsundoku-otaku/tsundoku/pull/273)
- Translations and quotes more organized/portable [@mrissaoussama](https://github.com/mrissaoussama) [#336](https://github.com/tsundoku-otaku/tsundoku/pull/336)
- A ton of Arabic translations [@OtakuArab](https://github.com/OtakuArab) [#327](https://github.com/tsundoku-otaku/tsundoku/pull/327)
- Alt titles are now searchable [@mrissaoussama](https://github.com/mrissaoussama) [#337](https://github.com/tsundoku-otaku/tsundoku/pull/337)
- Novel download queue improvements to prevent errors [@mrissaoussama](https://github.com/mrissaoussama) [#284](https://github.com/tsundoku-otaku/tsundoku/pull/284)
- Browse performance improvements [@mrissaoussama](https://github.com/mrissaoussama) [#354](https://github.com/tsundoku-otaku/tsundoku/pull/354)
- Reader status bar reordering + more [@mrissaoussama](https://github.com/mrissaoussama) [#318](https://github.com/tsundoku-otaku/tsundoku/pull/318)
- Some great improvements to custom sources, including {novelUrl} [@mrissaoussama](https://github.com/mrissaoussama) [#296](https://github.com/tsundoku-otaku/tsundoku/pull/296)
- Localnovel relative path improvements [@mrissaoussama](https://github.com/mrissaoussama) [#343](https://github.com/tsundoku-otaku/tsundoku/pull/343)
- Improve performance on library export notifications [@mrissaoussama](https://github.com/mrissaoussama) [#285](https://github.com/tsundoku-otaku/tsundoku/pull/285)
- Isolate custom JS snippet execution, expose action API [@mrissaoussama](https://github.com/mrissaoussama) [#370](https://github.com/tsundoku-otaku/tsundoku/pull/370)
- Custom source: Duplicate source under new name/site [@mrissaoussama](https://github.com/mrissaoussama) [#361](https://github.com/tsundoku-otaku/tsundoku/pull/361)
- Per-field metadata overrides [@mrissaoussama](https://github.com/mrissaoussama) [#308](https://github.com/tsundoku-otaku/tsundoku/pull/308)
- Edit manga now has an artist field [@mrissaoussama](https://github.com/mrissaoussama) [#278](https://github.com/tsundoku-otaku/tsundoku/pull/278)
- Compatibility with previous backups [@mrissaoussama](https://github.com/mrissaoussama) [#306](https://github.com/tsundoku-otaku/tsundoku/pull/306)
- URL path resolution in JsSource [@mrissaoussama](https://github.com/mrissaoussama) [#274](https://github.com/tsundoku-otaku/tsundoku/pull/274)
- ALt title import when tracking, case insensitive dupe check [@mrissaoussama](https://github.com/mrissaoussama) [#305](https://github.com/tsundoku-otaku/tsundoku/pull/305)
- Mass import improvements and resume counting [@mrissaoussama](https://github.com/mrissaoussama) [#288](https://github.com/tsundoku-otaku/tsundoku/pull/288)
- EPUBC ToC Subsection Fix [@mrissaoussama](https://github.com/mrissaoussama) [#315](https://github.com/tsundoku-otaku/tsundoku/pull/315)
- Added option to migrate skipped quick migrate entries [@mrissaoussama](https://github.com/mrissaoussama) [#315](https://github.com/tsundoku-otaku/tsundoku/pull/362)
- Anilist/MangaBaka alt titles support [@mrissaoussama](https://github.com/mrissaoussama) [#369](https://github.com/tsundoku-otaku/tsundoku/pull/369)
- Append clipboard added in edit quotes [@Rojikku](https://github.com/Rojikku) [#301](https://github.com/tsundoku-otaku/tsundoku/pull/301)
- Customsource improvements and url build fixes [@mrissaoussama](https://github.com/mrissaoussama) [#322](https://github.com/tsundoku-otaku/tsundoku/pull/322)
- Prevent duplicate custom sources [@mrissaoussama](https://github.com/mrissaoussama) [#294](https://github.com/tsundoku-otaku/tsundoku/pull/294)
- Added novel extension repos entry into browse settings [@mrissaoussama](https://github.com/mrissaoussama) [#304](https://github.com/tsundoku-otaku/tsundoku/pull/304)
- Empty chapters no longer qualify as downloads [@mrissaoussama](https://github.com/mrissaoussama) [#351](https://github.com/tsundoku-otaku/tsundoku/pull/351)
- Added bulk import/export, block duplicate imports [@mrissaoussama](https://github.com/mrissaoussama) [#303](https://github.com/tsundoku-otaku/tsundoku/pull/303)
- Tons of adjustments to novelprogress and scroll tracking [@mrissaoussama](https://github.com/mrissaoussama) [#332](https://github.com/tsundoku-otaku/tsundoku/pull/332)

### Fixed
- Make unread ch count update after fetching new chapters [@mrissaoussama](https://github.com/mrissaoussama) [#334](https://github.com/tsundoku-otaku/tsundoku/pull/334)
- Try new API first, should stop 1.6 errors [@mrissaoussama](https://github.com/mrissaoussama) [#368](https://github.com/tsundoku-otaku/tsundoku/pull/368)
- MangaBaka tracker fix - Remove old code, create OAuth app [@Rojikku](https://github.com/Rojikku) [#364](https://github.com/tsundoku-otaku/tsundoku/pull/364)
- Dedupe queue additions [@mrissaoussama](https://github.com/mrissaoussama) [#374](https://github.com/tsundoku-otaku/tsundoku/pull/374)
- Resolve library export urls properly in jssource [@mrissaoussama](https://github.com/mrissaoussama) [#357](https://github.com/tsundoku-otaku/tsundoku/pull/357)
- Fix rare textview crash [@mrissaoussama](https://github.com/mrissaoussama) [#371](https://github.com/tsundoku-otaku/tsundoku/pull/371)
- JS plugin delete-then-create race fix [@mrissaoussama](https://github.com/mrissaoussama) [#375](https://github.com/tsundoku-otaku/tsundoku/pull/375)
- Guard download cache serialization [@mrissaoussama](https://github.com/mrissaoussama) [#346](https://github.com/tsundoku-otaku/tsundoku/pull/346)
- Paginated library export to prevent potential OOM, added cancel to notif [@mrissaoussama](https://github.com/mrissaoussama) [#270](https://github.com/tsundoku-otaku/tsundoku/pull/270)
- Correct import stats when app is restarted [@mrissaoussama](https://github.com/mrissaoussama) [#272](https://github.com/tsundoku-otaku/tsundoku/pull/272)
- Consistent JS/custom tagging, fixed duplicate check, add options in library settings [@mrissaoussama](https://github.com/mrissaoussama) [#359](https://github.com/tsundoku-otaku/tsundoku/pull/359)
- Fix for an Injekt related exception tied to performance improvements, should keep performance [@mrissaoussama](https://github.com/mrissaoussama) [#352](https://github.com/tsundoku-otaku/tsundoku/pull/352)
- Properly fetch details and chapters through new getMangaUpdate [@mrissaoussama](https://github.com/mrissaoussama) [#363](https://github.com/tsundoku-otaku/tsundoku/pull/363)
- Fix download queue restart preference [@mrissaoussama](https://github.com/mrissaoussama) [#297](https://github.com/tsundoku-otaku/tsundoku/pull/297)
- Better handle old backups, better backup/restore performance [@mrissaoussama](https://github.com/mrissaoussama) [#297](https://github.com/tsundoku-otaku/tsundoku/pull/297)
- Volume keys no longer scroll while menu visible [@mrissaoussama](https://github.com/mrissaoussama) [#345](https://github.com/tsundoku-otaku/tsundoku/pull/345)
- Show chapter process in ddownload notification [@mrissaoussama](https://github.com/mrissaoussama) [#376](https://github.com/tsundoku-otaku/tsundoku/pull/3476)
- Custom source: Edit paged urls, keep card link [@mrissaoussama](https://github.com/mrissaoussama) [#356](https://github.com/tsundoku-otaku/tsundoku/pull/356)
- Pull to refresh spinner will be more patient [@mrissaoussama](https://github.com/mrissaoussama) [#321](https://github.com/tsundoku-otaku/tsundoku/pull/321)
- Improve massimport - Notification dedupe,v erious fixes [@mrissaoussama](https://github.com/mrissaoussama) [#333](https://github.com/tsundoku-otaku/tsundoku/pull/333)
- Deleage custom-source image fetch to base httpsource [@mrissaoussama](https://github.com/mrissaoussama) [#331](https://github.com/tsundoku-otaku/tsundoku/pull/331)
- Disable text selection; fix textview crash on select spam [@mrissaoussama](https://github.com/mrissaoussama) [#311](https://github.com/tsundoku-otaku/tsundoku/pull/311)
- Prevent issue where novel UI appeared in manga reader [@mrissaoussama](https://github.com/mrissaoussama) [#276](https://github.com/tsundoku-otaku/tsundoku/pull/276)
- CatalogueSource novel/manga sources [@mrissaoussama](https://github.com/mrissaoussama) [#309](https://github.com/tsundoku-otaku/tsundoku/pull/309)
- Mangabaka tracker new API update [@mrissaoussama](https://github.com/mrissaoussama) [#320](https://github.com/tsundoku-otaku/tsundoku/pull/320)
- Download ahead download states should no longer get stale values [@mrissaoussama](https://github.com/mrissaoussama) [#289](https://github.com/tsundoku-otaku/tsundoku/pull/289)
- Fix per-tab extension update badge [@mrissaoussama](https://github.com/mrissaoussama) [#277](https://github.com/tsundoku-otaku/tsundoku/pull/277)
- Prevent google translate returning literal null [@mrissaoussama](https://github.com/mrissaoussama) [#312](https://github.com/tsundoku-otaku/tsundoku/pull/312)
- Guard novel download queue lazycolumn against duplicate keys [@mrissaoussama](https://github.com/mrissaoussama) [#377](https://github.com/tsundoku-otaku/tsundoku/pull/377)
- EPUB: Preserve DC namespace prefix when stripping OPF prefixes [@mrissaoussama](https://github.com/mrissaoussama) [#344](https://github.com/tsundoku-otaku/tsundoku/pull/344)
- Remove invisible characters from filenames to prevent dl index issues [@mrissaoussama](https://github.com/mrissaoussama) [#307](https://github.com/tsundoku-otaku/tsundoku/pull/307)
- Novel reader orientation and TTS highlight fix [@mrissaoussama](https://github.com/mrissaoussama) [#310](https://github.com/tsundoku-otaku/tsundoku/pull/310)
- Fix library setting loading and tags [@mrissaoussama](https://github.com/mrissaoussama) [#291](https://github.com/tsundoku-otaku/tsundoku/pull/291)
- Quick migrate should now duplicate check properly [@mrissaoussama](https://github.com/mrissaoussama) [#300](https://github.com/tsundoku-otaku/tsundoku/pull/300)
- Customesource leaking baseUrl with shared extension [@mrissaoussama](https://github.com/mrissaoussama) [#298](https://github.com/tsundoku-otaku/tsundoku/pull/298)
- Fetch json parse failrues (jsplugin) [@mrissaoussama](https://github.com/mrissaoussama) [#295](https://github.com/tsundoku-otaku/tsundoku/pull/295)
- Fix a rare translation queue exception [@mrissaoussama](https://github.com/mrissaoussama) [#286](https://github.com/tsundoku-otaku/tsundoku/pull/286)
- Fix some repositories not being registered properly [@mrissaoussama](https://github.com/mrissaoussama) [#330](https://github.com/tsundoku-otaku/tsundoku/pull/330)
- Added missing proguard rule to fix zstd requests [@mrissaoussama](https://github.com/mrissaoussama) [#353](https://github.com/tsundoku-otaku/tsundoku/pull/353)

### Other
- Merged v0.20.1 from Mihon [@Rojikku](https://github.com/Rojikku) [#356](https://github.com/tsundoku-otaku/tsundoku/pull/356)
- Deprecate RefreshContext for 1.6 [@Rojikku](https://github.com/Rojikku) [#325](https://github.com/tsundoku-otaku/tsundoku/pull/325)
- Exposed reader events and runtime state to JS [@mrissaoussama](https://github.com/mrissaoussama) [#350](https://github.com/tsundoku-otaku/tsundoku/pull/350)
- jsplugins should surface fetch errors [@mrissaoussama](https://github.com/mrissaoussama) [#293](https://github.com/tsundoku-otaku/tsundoku/pull/293)
- Improve extension repo URL format parsing [@mrissaoussama](https://github.com/mrissaoussama) [#316](https://github.com/tsundoku-otaku/tsundoku/pull/316)
- Optimize bulk data clearing and chapter removal [@mrissaoussama](https://github.com/mrissaoussama) [#313](https://github.com/tsundoku-otaku/tsundoku/pull/313)
- Dismiss groups, toggle group select, filter source priority list [@mrissaoussama](https://github.com/mrissaoussama) [#314](https://github.com/tsundoku-otaku/tsundoku/pull/314)
- Merged v0.20.0 from Mihon [@mrissaoussama](https://github.com/mrissaoussama) [#324](https://github.com/tsundoku-otaku/tsundoku/pull/324)
- Merged df37d81 from Mihon [@mrissaoussama](https://github.com/mrissaoussama) [#281](https://github.com/tsundoku-otaku/tsundoku/pull/281)
- Merged a2f3ec9 from Mihon [@Rojikku](https://github.com/Rojikku) [#251](https://github.com/tsundoku-otaku/tsundoku/pull/251)


## [v0.2.0] - 2026-06-11
### Added
- Tap zones for novels [@mrissaoussama](https://github.com/mrissaoussama) [#210](https://github.com/tsundoku-otaku/tsundoku/pull/210)
- Open EPUBs with app, export with CSS/JS [@mrissaoussama](https://github.com/mrissaoussama) [#227](https://github.com/tsundoku-otaku/tsundoku/pull/227)
- Ranobedb and mangabaka trackers [@mrissaoussama](https://github.com/mrissaoussama) [#235](https://github.com/tsundoku-otaku/tsundoku/pull/235)
- Sources can now integrate with SourceTracker, so the sources can add/remove content, or mark it as read, based on tracker [@mrissaoussama](https://github.com/mrissaoussama) [#232](https://github.com/tsundoku-otaku/tsundoku/pull/232)

### Changed
- Novel downloads will be saved as zip format [@mrissaoussama](https://github.com/mrissaoussama) [#202](https://github.com/tsundoku-otaku/tsundoku/pull/202)
- TTS speed/pitch range increased from 0.5x–2.0x to 0.5x–6.0x [@mrissaoussama](https://github.com/mrissaoussama) [#215](https://github.com/tsundoku-otaku/tsundoku/pull/215)
- Overhaul of novel reader backends, TTS has a floating playback control [@mrissaoussama](https://github.com/mrissaoussama) [#215](https://github.com/tsundoku-otaku/tsundoku/pull/215)

### Improved
- Translation: NVIDIA NIM, Cache reliability, auto-translation option, better error handling/UX, and rendering improvements [@mrissaoussama](https://github.com/mrissaoussama) [#218](https://github.com/tsundoku-otaku/tsundoku/pull/218)
- MassImport Pause/Resume, skip sources with consecutive failures config [@mrissaoussama](https://github.com/mrissaoussama) [#233](https://github.com/tsundoku-otaku/tsundoku/pull/233)
- Mass import streams better, has a timeout, and improved pause/resume [@mrissaoussama](https://github.com/mrissaoussama) [#242](https://github.com/tsundoku-otaku/tsundoku/pull/242)
- TTS - Paragraph naviation, chapter auto-advance [@mrissaoussama](https://github.com/mrissaoussama) [#225](https://github.com/tsundoku-otaku/tsundoku/pull/225)
- Novellist webview tracker login [@mrissaoussama](https://github.com/mrissaoussama) [#230](https://github.com/tsundoku-otaku/tsundoku/pull/230)
- Novel Viewer Improvements - Refactors JS with infinite scroll, and more detailed metadata. [@mrissaoussama](https://github.com/mrissaoussama) [#198](https://github.com/tsundoku-otaku/tsundoku/pull/198)
- Improve novel image loading and support SVGs [@mrissaoussama](https://github.com/mrissaoussama) [#253](https://github.com/tsundoku-otaku/tsundoku/pull/253)
- Reader performance improvement by chunking text [@mrissaoussama](https://github.com/mrissaoussama) [#258](https://github.com/tsundoku-otaku/tsundoku/pull/258)
- Persist translation queue across restarts, group by series [@mrissaoussama](https://github.com/mrissaoussama) [#244](https://github.com/tsundoku-otaku/tsundoku/pull/244)
- Novel description screen now supports novel searches when tapping novel title [@mrissaoussama](https://github.com/mrissaoussama) [#207](https://github.com/tsundoku-otaku/tsundoku/pull/207)
- Library search performance improved, removed redundant parsing [@mrissaoussama](https://github.com/mrissaoussama) [#247](https://github.com/tsundoku-otaku/tsundoku/pull/247)
- Webview constants refactor, also fixes (non-infinite) scroll having dividers - Changes that affect custom CSS/JS [@mrissaoussama](https://github.com/mrissaoussama) [#209](https://github.com/tsundoku-otaku/tsundoku/pull/209)
- JS Plugin runtime, writes improved [@mrissaoussama](https://github.com/mrissaoussama) [#245](https://github.com/tsundoku-otaku/tsundoku/pull/245)
- Added support for missing wrap function for JS plugins, and native cheerio support [@mrissaoussama](https://github.com/mrissaoussama) [#239](https://github.com/tsundoku-otaku/tsundoku/pull/239)
- Enhanced DOM compatibility and multi-page fetching [@mrissaoussama](https://github.com/mrissaoussama) [#252](https://github.com/tsundoku-otaku/tsundoku/pull/252)
- Mass import chunks to avoid memory errors, has better caching and redundancy checking, improve UI [@mrissaoussama](https://github.com/mrissaoussama) [#214](https://github.com/tsundoku-otaku/tsundoku/pull/214)
- Browse should properly filter manga and novel sources [@mrissaoussama](https://github.com/mrissaoussama) [#246](https://github.com/tsundoku-otaku/tsundoku/pull/246)


### Fix
- Emergency fix for novelextension type to stop crash [@Rojikku](https://github.com/Rojikku) [#251](https://github.com/tsundoku-otaku/tsundoku/pull/251)
- Fix TTS crashes, and issues with chapter change and rendering [@mrissaoussama](https://github.com/mrissaoussama)[#251](https://github.com/tsundoku-otaku/tsundoku/pull/251)
- Make JS scripts regardless of inf scroll [@mrissaoussama](https://github.com/mrissaoussama) [#220](https://github.com/tsundoku-otaku/tsundoku/pull/220)
- Always serve cached translations [@mrissaoussama](https://github.com/mrissaoussama) [#236](https://github.com/tsundoku-otaku/tsundoku/pull/236)
- Exclude stubsource from localnovelpageloader [@mrissaoussama](https://github.com/mrissaoussama) [#236](https://github.com/tsundoku-otaku/tsundoku/pull/236)
- JS Source URL normalization [@mrissaoussama](https://github.com/mrissaoussama) [#231](https://github.com/tsundoku-otaku/tsundoku/pull/231)
- Fix service restrictions and background start crashes [@mrissaoussama](https://github.com/mrissaoussama) [#243](https://github.com/tsundoku-otaku/tsundoku/pull/243)
- Library filter OOM fix [@mrissaoussama](https://github.com/mrissaoussama) [#261](https://github.com/tsundoku-otaku/tsundoku/pull/261)
- Change default setting type to text in JsSource [@mrissaoussama](https://github.com/mrissaoussama) [#267](https://github.com/tsundoku-otaku/tsundoku/pull/267)
- Library settings now has per-type extension cache [@mrissaoussama](https://github.com/mrissaoussama) [#259](https://github.com/tsundoku-otaku/tsundoku/pull/259)
- Encoding issues when parsing jssource chapters [@mrissaoussama](https://github.com/mrissaoussama) [#224](https://github.com/tsundoku-otaku/tsundoku/pull/224)
- Fix accuracy of mass import notification [@mrissaoussama](https://github.com/mrissaoussama) [#254](https://github.com/tsundoku-otaku/tsundoku/pull/254)
- Fix accuracy of mass import notification [@mrissaoussama](https://github.com/mrissaoussama) [#254](https://github.com/tsundoku-otaku/tsundoku/pull/254)
- Properly remove TTS notification when stopped, more TTS states [@mrissaoussama](https://github.com/mrissaoussama) [#217](https://github.com/tsundoku-otaku/tsundoku/pull/217)
- Manga mass import URL with JS plugins [@mrissaoussama](https://github.com/mrissaoussama) [#197](https://github.com/tsundoku-otaku/tsundoku/pull/197)
- Throw errors properly instead of showing them as content in JS plugins [@mrissaoussama](https://github.com/mrissaoussama) [#262](https://github.com/tsundoku-otaku/tsundoku/pull/262)
- Fix custom fonts not working with local files [@mrissaoussama](https://github.com/mrissaoussama) [#237](https://github.com/tsundoku-otaku/tsundoku/pull/237)
- Imrpove NovelList session handling and fix API errors [@mrissaoussama](https://github.com/mrissaoussama) [#249](https://github.com/tsundoku-otaku/tsundoku/pull/249)
- Correctly recognize .zip archives [@mrissaoussama](https://github.com/mrissaoussama) [#226](https://github.com/tsundoku-otaku/tsundoku/pull/226)
- Improve translation reliability and interactions with images; Bug with short chapters [@mrissaoussama](https://github.com/mrissaoussama) [#232](https://github.com/tsundoku-otaku/tsundoku/pull/232)
- Make Grid items better respect max lines limits in library [@mrissaoussama](https://github.com/mrissaoussama) [#216](https://github.com/tsundoku-otaku/tsundoku/pull/216)
- TextView Regex; Short chapter detection false positives [@mrissaoussama](https://github.com/mrissaoussama) [#225](https://github.com/tsundoku-otaku/tsundoku/pull/225)
- Fix TTS service lifecycle and background sync [@mrissaoussama](https://github.com/mrissaoussama) [#255](https://github.com/tsundoku-otaku/tsundoku/pull/255)
- Update library unread counts when marking chapters as read [@mrissaoussama](https://github.com/mrissaoussama) [#240](https://github.com/tsundoku-otaku/tsundoku/pull/240)
- Massimport throughput/threading [@mrissaoussama](https://github.com/mrissaoussama) [#263](https://github.com/tsundoku-otaku/tsundoku/pull/263)
- Fix HTML vs plain text detection [@mrissaoussama](https://github.com/mrissaoussama) [#223](https://github.com/tsundoku-otaku/tsundoku/pull/223)

### Other
- Internationalize mass-import strings, add confirmation dialogues [@mrissaoussama](https://github.com/mrissaoussama) [#206](https://github.com/tsundoku-otaku/tsundoku/pull/206)
- Better detect novels via proeprty, drop reflection [@mrissaoussama](https://github.com/mrissaoussama) [#257](https://github.com/tsundoku-otaku/tsundoku/pull/257)
- Expanded custom HTTP engine options [@mrissaoussama](https://github.com/mrissaoussama) [#250](https://github.com/tsundoku-otaku/tsundoku/pull/250)
- Added tsundoku specific extensions, so apps can avoid appearing as manga sources in other apps [@mrissaoussama](https://github.com/mrissaoussama) [#238](https://github.com/tsundoku-otaku/tsundoku/pull/238)
- Implement RefreshContext interface for getChapterList, enabling extensions to avoid redundant requests [@Rojikku](https://github.com/Rojikku) [#260](https://github.com/tsundoku-otaku/tsundoku/pull/260)


## [v0.1.4] - 2026-05-09
### Added
- Move by URL [@mrissaoussama](https://github.com/mrissaoussama) [#163](https://github.com/tsundoku-otaku/tsundoku/pull/163)
- Add ability to mark short (non-scroll) chapters as read instantly [@mrissaoussama](https://github.com/mrissaoussama) [#175](https://github.com/tsundoku-otaku/tsundoku/pull/175)
- Ability to remove local novels via popup after removing from library [@mrissaoussama](https://github.com/mrissaoussama) [#164](https://github.com/tsundoku-otaku/tsundoku/pull/164)
- Vertical scroll/slider functionality [@mrissaoussama](https://github.com/mrissaoussama) [#176](https://github.com/tsundoku-otaku/tsundoku/pull/176)
- Support for markdown localnovels [@mrissaoussama](https://github.com/mrissaoussama) [#180](https://github.com/tsundoku-otaku/tsundoku/pull/180)
- JS protobuf support [@mrissaoussama](https://github.com/mrissaoussama) [#192](https://github.com/tsundoku-otaku/tsundoku/pull/192)


### Improved
- TTS settings, option to background with notification, and add button to resume reading from top paragraph in view [@mrissaoussama](https://github.com/mrissaoussama) [#179](https://github.com/tsundoku-otaku/tsundoku/pull/179)
- Custom sources should keep a stable ID when renamed, and improved some fetcher logic [@mrissaoussama](https://github.com/mrissaoussama) [#186](https://github.com/tsundoku-otaku/tsundoku/pull/186)
- Shiny new import EPUB process [@mrissaoussama](https://github.com/mrissaoussama) [#177](https://github.com/tsundoku-otaku/tsundoku/pull/177)
- Improved EPUB chapter parsing with multiple volumes and repeated chapter names [@mrissaoussama](https://github.com/mrissaoussama) [#182](https://github.com/tsundoku-otaku/tsundoku/pull/182)
- Better detection of chapter lists from EPUBs [@mrissaoussama](https://github.com/mrissaoussama) [#178](https://github.com/tsundoku-otaku/tsundoku/pull/178)
- Search prefixes, made case insensitive, and performance improvements [@mrissaoussama](https://github.com/mrissaoussama) [#189](https://github.com/tsundoku-otaku/tsundoku/pull/189)
- Duplicate screen and mass import [@mrissaoussama](https://github.com/mrissaoussama) [#163](https://github.com/tsundoku-otaku/tsundoku/pull/163)
- Mass import performance [@mrissaoussama](https://github.com/mrissaoussama) [#187](https://github.com/tsundoku-otaku/tsundoku/pull/187)
- Show include/exclude icon on tag chips [@mrissaoussama](https://github.com/mrissaoussama) [#168](https://github.com/tsundoku-otaku/tsundoku/pull/168)
- Local novels now show under downloaded-only [@mrissaoussama](https://github.com/mrissaoussama) [#169](https://github.com/tsundoku-otaku/tsundoku/pull/169)
- Avoid webview color flashes, and improve JS snippet handling [@mrissaoussama](https://github.com/mrissaoussama) [#170](https://github.com/tsundoku-otaku/tsundoku/pull/170)
- Hide manga should hide manga-only screens from search index [@mrissaoussama](https://github.com/mrissaoussama) [#172](https://github.com/tsundoku-otaku/tsundoku/pull/172)
- Visual feedback for tag/extension refreshes [@mrissaoussama](https://github.com/mrissaoussama) [#150](https://github.com/tsundoku-otaku/tsundoku/pull/150)
- Paragraph auto-split [@mrissaoussama](https://github.com/mrissaoussama) [#162](https://github.com/tsundoku-otaku/tsundoku/pull/162)
- Novel-specific keep screen on setting [@mrissaoussama](https://github.com/mrissaoussama) [#199](https://github.com/tsundoku-otaku/tsundoku/pull/199)


### Fixed
- Fixed issue where some chapters wouldn't be marked read [@mrissaoussama](https://github.com/mrissaoussama) [#148](https://github.com/tsundoku-otaku/tsundoku/pull/148)
- No longer hide manga browse tabs with combined library [@mrissaoussama](https://github.com/mrissaoussama) [#193](https://github.com/tsundoku-otaku/tsundoku/pull/193)
- JS Plugins can now use `end()` [@mrissaoussama](https://github.com/mrissaoussama) [#184](https://github.com/tsundoku-otaku/tsundoku/pull/184)
- Added padding to edit mode to prevent keyboard overlap [@mrissaoussama](https://github.com/mrissaoussama) [#171](https://github.com/tsundoku-otaku/tsundoku/pull/171)
- Fixed MAL login [@mrissaoussama](https://github.com/mrissaoussama) [#174](https://github.com/tsundoku-otaku/tsundoku/pull/174)
- Download count badge and its visibility [@mrissaoussama](https://github.com/mrissaoussama) [#194](https://github.com/tsundoku-otaku/tsundoku/pull/194)
- Webview scrollbar [@mrissaoussama](https://github.com/mrissaoussama) [#183](https://github.com/tsundoku-otaku/tsundoku/pull/183)
- Fix added MD support (accidental reversion)  [@Rojikku](https://github.com/Rojikku) [#195](https://github.com/tsundoku-otaku/tsundoku/pull/195)
- Snippet code field should focus when editing [@mrissaoussama](https://github.com/mrissaoussama) [#167](https://github.com/tsundoku-otaku/tsundoku/pull/167)
- JS Plugin entries now refresh with global updates [@mrissaoussama](https://github.com/mrissaoussama) [#151](https://github.com/tsundoku-otaku/tsundoku/pull/151)
- JS when using infinite scroll now applies [@mrissaoussama](https://github.com/mrissaoussama) [#162](https://github.com/tsundoku-otaku/tsundoku/pull/162)
- Centy empty-state subtitle text [@mrissaoussama](https://github.com/mrissaoussama) [#166](https://github.com/tsundoku-otaku/tsundoku/pull/166)
- Fixed jsource library updates, links. Improved massimport and browse pagination. [@mrissaoussama](https://github.com/mrissaoussama) [#149](https://github.com/tsundoku-otaku/tsundoku/pull/149)


## [v0.1.3] - 2026-04-10
### Changed
- Set default of "download chapter images" to true  [@Rojikku](https://github.com/Rojikku) [eee423d](https://github.com/tsundoku-otaku/tsundoku/commit/eee423d14a29ca71e8816350cd4b97a210be1330)
- Removed some defaults from the bottom reader bar  [@Rojikku](https://github.com/Rojikku) [#96](https://github.com/tsundoku-otaku/tsundoku/pull/96)

### Added
- Add Edit mode to edit chapters, fixes to images to make this work [@mrissaoussama](https://github.com/mrissaoussama) [#82](https://github.com/tsundoku-otaku/tsundoku/pull/82)
- Added Excerpt Notes/In-Reader Quotes. Save arbitrary/highlighted text, associated to certain chapters, and allow editing and reordering. Saved to a json file in `quotes`  [@Rojikku](https://github.com/Rojikku) [#96](https://github.com/tsundoku-otaku/tsundoku/pull/96) Improved UI in [#136](https://github.com/tsundoku-otaku/tsundoku/pull/136)

### Improved
- EPUB imports should have their descriptions properly parsed. [@mrissaoussama](https://github.com/mrissaoussama) [#137](https://github.com/tsundoku-otaku/tsundoku/pull/137)
- MassImport will now also work with Manga [@mrissaoussama](https://github.com/mrissaoussama) [#142](https://github.com/tsundoku-otaku/tsundoku/pull/142)
- Regex improved to faster versions [@Palloxin] [#147](https://github.com/tsundoku-otaku/tsundoku/pull/147)
- Expanded JS compatibility [@mrissaoussama](https://github.com/mrissaoussama) [#146](https://github.com/tsundoku-otaku/tsundoku/pull/146)
- LNreader backups should now restore downloaded chapters and covers. [@mrissaoussama](https://github.com/mrissaoussama) [#145](https://github.com/tsundoku-otaku/tsundoku/pull/145)

### Fixed
- Fixed tapping novel name opening a manga search instead of novel [@mrissaoussama](https://github.com/mrissaoussama) [#143](https://github.com/tsundoku-otaku/tsundoku/pull/143)
- Improve HTML file detection which should fix some issues with downloaded content. [@mrissaoussama](https://github.com/mrissaoussama) [#133](https://github.com/tsundoku-otaku/tsundoku/pull/133)
- Don't download next on local novels/epubs [@mrissaoussama](https://github.com/mrissaoussama) [#139](https://github.com/tsundoku-otaku/tsundoku/pull/139)
- Fixed bottom bar resizing [@Rojikku](https://github.com/Rojikku) [#96](https://github.com/tsundoku-otaku/tsundoku/pull/96)
- Fixed extension filter option formatting [@mrissaoussama](https://github.com/mrissaoussama) [#138](https://github.com/tsundoku-otaku/tsundoku/pull/138)
- Refresh library when deleting a category [@Rojikku](https://github.com/Rojikku)  [#134](https://github.com/tsundoku-otaku/tsundoku/pull/134)
- Rare issue with OS app killing and source detection [@mrissaoussama](https://github.com/mrissaoussama) [#144](https://github.com/tsundoku-otaku/tsundoku/pull/144)
- Fixed ttf font importing [@Rojikku](https://github.com/Rojikku)  [#135](https://github.com/tsundoku-otaku/tsundoku/pull/135)

### Other
- Merged Mihon [25d4bf5](https://github.com/mihonapp/mihon/commit/25d4bf5e2ffdcb84f6469f5e0a81108777a98e85) [@Rojikku](https://github.com/Rojikku)


## [v0.1.2] - 2026-03-22
### Changed
- Decode HTML entities in JS manga title/descriptions `I&#x27;m` > `I'm` [@mrissaoussama](https://github.com/mrissaoussama) [#76](https://github.com/tsundoku-otaku/tsundoku/pull/76)
- Support for text selection in TextView [@Rojikku](https://github.com/Rojikku) [@mrissaoussama](https://github.com/mrissaoussama) [#95](https://github.com/tsundoku-otaku/tsundoku/pull/95)

### Improved
- New sorting option based on source name [@mrissaoussama](https://github.com/mrissaoussama) [#41](https://github.com/tsundoku-otaku/tsundoku/pull/41)
- Duplicate finder now has category filter [@mrissaoussama](https://github.com/mrissaoussama) [#41](https://github.com/tsundoku-otaku/tsundoku/pull/41)
- Hid Quick migration, removed from unnecessary places, added category option [@mrissaoussama](https://github.com/mrissaoussama) [#43](https://github.com/tsundoku-otaku/tsundoku/pull/43)
- Improve library performance when using filters and sorters [@mrissaoussama](https://github.com/mrissaoussama) [#55](https://github.com/tsundoku-otaku/tsundoku/pull/55)
- Add Enable/Disable for Extension Repos [@mrissaoussama](https://github.com/mrissaoussama) [#50](https://github.com/tsundoku-otaku/tsundoku/pull/50)
- Improved novel reader settings UI [@Rojikku](https://github.com/Rojikku) [#49](https://github.com/tsundoku-otaku/tsundoku/pull/49)
- Fix Epub import to add to library (Not just inside source) and add specific category to import [@mrissaoussama](https://github.com/mrissaoussama) [#70](https://github.com/tsundoku-otaku/tsundoku/pull/70)
- Improved novel edit UI [@Rojikku](https://github.com/Rojikku) [#72](https://github.com/tsundoku-otaku/tsundoku/pull/72)
- Add `.nomedia` file to `localnovels` and `lnreader_plugins` dirs [@mrissaoussama](https://github.com/mrissaoussama) [#75](https://github.com/tsundoku-otaku/tsundoku/pull/75)
- Fix whiteflashes with webview on older android [@mrissaoussama](https://github.com/mrissaoussama) [#77](https://github.com/tsundoku-otaku/tsundoku/pull/77)
- EPUB improvements - CSS/JS Support, details.json, description/genre parsing [@mrissaoussama](https://github.com/mrissaoussama) [#77](https://github.com/tsundoku-otaku/tsundoku/pull/77)

### Added
- Toggle under settings > Appearance that hides most manga UI elements[@mrissaoussama](https://github.com/mrissaoussama) [#48](https://github.com/tsundoku-otaku/tsundoku/pull/48)
- Advanced Local Source EPUB volume ordering (Multiple EPUBs in one Novel) [Guide](https://tsundoku-otaku.github.io/docs/guides/local-source/novels) [@mrissaoussama](https://github.com/mrissaoussama) [#71](https://github.com/tsundoku-otaku/tsundoku/pull/71)
- Toggle under settings > Advanced that hides source name under manga details (For screenshots/bug reporting) [@mrissaoussama](https://github.com/mrissaoussama) [#41](https://github.com/tsundoku-otaku/tsundoku/pull/41)
- Customizable novel reader bottom toolbar [@Rojikku](https://github.com/Rojikku) [#45](https://github.com/tsundoku-otaku/tsundoku/pull/45)
- Support lnreader repo add link [@mrissaoussama](https://github.com/mrissaoussama) [#47](https://github.com/tsundoku-otaku/tsundoku/pull/47)

### Fixed
- Telemetry [@Rojikku](https://github.com/Rojikku) [d4ec8df](https://github.com/tsundoku-otaku/tsundoku/commit/d4ec8dff90707ddabfb39a49be678e3ccc7e7ba2)
- Updates tab didn't show all items properly when showing one entry per novel [@mrissaoussama](https://github.com/mrissaoussama) [#41](https://github.com/tsundoku-otaku/tsundoku/pull/41)
- Improve storagemanager and directory creation to hopefully prevent issues with android 8 [@mrissaoussama](https://github.com/mrissaoussama) [#44](https://github.com/tsundoku-otaku/tsundoku/pull/44) [#56](https://github.com/tsundoku-otaku/tsundoku/pull/56)
- Automatically refresh covers when auto-adding an EPUB to library [@Rojikku](https://github.com/Rojikku) [#80](https://github.com/tsundoku-otaku/tsundoku/pull/80)
- Prevent keyboard overlap with new Edit UI Desc screen [@Rojikku](https://github.com/Rojikku) [#81](https://github.com/tsundoku-otaku/tsundoku/pull/81)

### Other
- Merged Mihon [2f9edb5](https://github.com/mihonapp/mihon/commit/2f9edb551fb2255c11ccd8452a080e87b9c963eb) [@Rojikku](https://github.com/Rojikku)
- Removed `(JS)` from extension add screen, keeping yellow badge [@mrissaoussama](https://github.com/mrissaoussama) [#46](https://github.com/tsundoku-otaku/tsundoku/pull/46)

## [v0.1.1] - 2026-03-17
### Improved
- Optimized Novel Delay Sliders and expanded ranges [@Rojikku](https://github.com/Rojikku) [5e220d2](https://github.com/tsundoku-otaku/tsundoku/commit/5e220d284ed5e71d5c422c1577cfcb0c26c47ff3)
- Database Maintenance can happen in background as WorkerManager job [@mrissaoussama](https://github.com/mrissaoussama) [#32](https://github.com/tsundoku-otaku/tsundoku/pull/32)
- Library clear/clean operations can happen in background as WorkerManager job [@mrissaoussama](https://github.com/mrissaoussama) [#33](https://github.com/tsundoku-otaku/tsundoku/pull/33)
- Added pagination to updates screen (Allows dynamic loading of update history) [@mrissaoussama](https://github.com/mrissaoussama) [#35](https://github.com/tsundoku-otaku/tsundoku/pull/35)
- Added Gemini to translation options [@mrissaoussama](https://github.com/mrissaoussama) [#38](https://github.com/tsundoku-otaku/tsundoku/pull/38)

### Changed
- Corrected release logo color to match scheme with other releases (Lighter color) [@Rojikku](https://github.com/Rojikku) [e3fa1dc](https://github.com/tsundoku-otaku/tsundoku/commit/9eb8e1f0a23c9e3be986dbc657814c5ede4e56a2)

### Fixed
- Added safeguards to prevent Out of Memory issues with library exportation [@mrissaoussama](https://github.com/mrissaoussama) [#36](https://github.com/tsundoku-otaku/tsundoku/pull/36)
- Browse source paging isolation and filter preset icons [@mrissaoussama](https://github.com/mrissaoussama) [#37](https://github.com/tsundoku-otaku/tsundoku/pull/37)
- Switching chapters restores novel scroll position [@mrissaoussama](https://github.com/mrissaoussama) [#39](https://github.com/tsundoku-otaku/tsundoku/pull/39)
- Added Out of Memory safeguards to importer, storage handling fix, and "various fixes" [@mrissaoussama](https://github.com/mrissaoussama) [#40](https://github.com/tsundoku-otaku/tsundoku/pull/40)

### Other
- Merged Mihon [f6b2684](https://github.com/mihonapp/mihon/commit/f6b2684323569ef0eb23e143cc5d65d7cc1aae3c) [@Rojikku](https://github.com/Rojikku)
- Batch track queries in stats screen to fix N+1 [@mrissaoussama](https://github.com/mrissaoussama) [#34](https://github.com/tsundoku-otaku/tsundoku/pull/34)


## [v0.1.0] - 2026-03-06
### Improved
- Add lnreader-based grey color scheme [@Rojikku](https://github.com/Rojikku) [#2](https://github.com/tsundoku-otaku/tsundoku/pull/2)
- Rebrand from Mihon [@Rojikku](https://github.com/Rojikku) [#5](https://github.com/tsundoku-otaku/tsundoku/pull/5)

### Added
- Novel reading features [@mrissaoussama](https://github.com/mrissaoussama)
- Support lnreader JS plugins [@mrissaoussama](https://github.com/mrissaoussama)
- Support user configurable "custom extensions" [@mrissaoussama](https://github.com/mrissaoussama)
- Infinite load reading [@mrissaoussama](https://github.com/mrissaoussama)
- Import lnreader backups [@mrissaoussama](https://github.com/mrissaoussama)
- Download rate limiting options [@mrissaoussama](https://github.com/mrissaoussama)
- EPUB and local novel support [@mrissaoussama](https://github.com/mrissaoussama)
- TTS [@mrissaoussama](https://github.com/mrissaoussama)
- **Translation System**: Chapter translation with configurable engines, smart language detection, real-time translation mode, contextual anchoring, EPUB export, translation queue screen, shared storage, chunk retry, CBZ support, localization
- **Custom Source Builder**: CSS-selector-based source creation, "base on existing extension" cloning, WebView guided wizard, manual editor, import/export/share, test harness, site framework detection (Madara, LightNovelWP, etc.)
- **Duplicate Detection**: Library duplicate finder with sortable FlowRow chips, source priority screen with per-source override rules, tracker-based duplicate detection
- **Quick Migration**: One-tap migration between sources with configurable chapter/category/tracking transfer
- **Mass Import**: Batch import from sources with per-extension throttling overrides, duplicate counting fix
- **Browse Screen Enhancements**: Jump-to-page, page range loading, back confirmation


[Unreleased]: https://github.com/tsundoku-otaku/tsundoku/compare/v0.3.4...main
[v0.3.4]: https://github.com/tsundoku-otaku/tsundoku/compare/v0.3.3...v0.3.4
[v0.3.3]: https://github.com/tsundoku-otaku/tsundoku/compare/v0.3.2...v0.3.3
[v0.3.2]: https://github.com/tsundoku-otaku/tsundoku/compare/v0.3.1...v0.3.2
[v0.3.1]: https://github.com/tsundoku-otaku/tsundoku/compare/v0.3.0...v0.3.1
[v0.3.0]: https://github.com/tsundoku-otaku/tsundoku/compare/v0.2.0...v0.3.0
[v0.2.0]: https://github.com/tsundoku-otaku/tsundoku/compare/v0.1.4...v0.2.0
[v0.1.4]: https://github.com/tsundoku-otaku/tsundoku/compare/v0.1.3...v0.1.4
[v0.1.3]: https://github.com/tsundoku-otaku/tsundoku/compare/v0.1.2...v0.1.3
[v0.1.2]: https://github.com/tsundoku-otaku/tsundoku/compare/v0.1.1...v0.1.2
[v0.1.1]: https://github.com/tsundoku-otaku/tsundoku/compare/v0.1.0...v0.1.1
[v0.1.0]: https://github.com/tsundoku-otaku/tsundoku/compare/5b88f88...v0.1.0

## [Mihon]
This project was originally forked from Mihon, and, while we keep separate version numbers, we would like to note in our changelog when we merge from upstream, and link to their changelog to try to give appropriate credit.
This project is greatly advantaged by building off all of their work, and their continued contributions!

Merged from v0.20.4 [df65072](https://github.com/mihonapp/mihon/commit/df6507256acce8e7f3660783a3db6dbd1a31b6b5)
Merged from v0.20.1 [a8d3e39](https://github.com/mihonapp/mihon/commit/a8d3e397794aa7ecf51e1a8a85f9c247c14b1430)
Merged from v0.20.0 [19f1d00](https://github.com/mihonapp/mihon/commit/19f1d00fcbef6ab7783066ff9ae8e377f696b231)
Merged from v0.19.9 [7a91796](https://github.com/mihonapp/mihon/commit/7a917968e3bf71c4a665e6655a550877d81ead1d)
Merged from v0.19.7 [25d4bf5](https://github.com/mihonapp/mihon/commit/25d4bf5e2ffdcb84f6469f5e0a81108777a98e85)
Merged from v0.19.4 [81871a3](https://github.com/mihonapp/mihon/commit/81871a34694c8e408d907731292b7266c5b993cc)
Forked from Mihon v0.19.3 [7161bc2](https://github.com/mihonapp/mihon/commit/7161bc2e825bdfd66a1829f7dce42bd0570b1008)

[mihon]: https://github.com/mihonapp/mihon/blob/df6507256acce8e7f3660783a3db6dbd1a31b6b5/CHANGELOG.md
### Fixed
- "Flash screen on page change" making the screen full black ([@AntsyLich](https://github.com/AntsyLich)) ([`38d6ab8`](https://github.com/mihonapp/mihon/commit/38d6ab80ce868707829dbc81de4170afe3c2f2a5))
- Faulty MangaUpdates score in database ([@AntsyLich](https://github.com/AntsyLich)) ([`a024218`](https://github.com/mihonapp/mihon/commit/a024218410953a389b8af4880fa7ae6cc30124a2))
- Updating extension not reflecting correctly ([@AntsyLich](https://github.com/AntsyLich)) ([`cb06898`](https://github.com/mihonapp/mihon/commit/cb068984303f811692531bf6f14902ae118d8ac7))
- Inconsistent button height in "Data and storage" for some languages ([@theolm](https://github.com/theolm)) ([#202](https://github.com/mihonapp/mihon/pull/202))
- Chapter not being marked as read locally when refreshing Enhanced Trackers ([@Secozzi](https://github.com/Secozzi)) ([#219](https://github.com/mihonapp/mihon/pull/219))

### Other
- Make `last_modified_at` field in database be `0` on insert ([@kaiserbh](https://github.com/kaiserbh)) ([#113](https://github.com/mihonapp/mihon/pull/113))
- Remove usage of `.not()` where possible in code ([@AntsyLich](https://github.com/AntsyLich)) ([`3940740`](https://github.com/mihonapp/mihon/commit/39407407f282dbb7fa972b12053c26b3e3bd66d8))
- Use type-safe project accessors ([@theolm](https://github.com/theolm)) ([#194](https://github.com/mihonapp/mihon/pull/194))
- Legacy tracker model properties now has the same type as the domain ones ([@AntsyLich](https://github.com/AntsyLich)) ([#245](https://github.com/mihonapp/mihon/pull/245))

## [v0.16.1] - 2024-01-18
### Changed
- Branding to Mihon (for references we missed) ([@AntsyLich](https://github.com/AntsyLich)) ([`6539406`](https://github.com/mihonapp/mihon/commit/653940613d661eb371aab3b3c3a8181e4e308c43))
- Preview builds are now called Beta builds ([@AntsyLich](https://github.com/AntsyLich)) ([`3c3a1cd`](https://github.com/mihonapp/mihon/commit/3c3a1cd448ab1f653ddd12b2afe0cba38968d1b9))

### Fixed
- App icon not following the [specification](https://developer.android.com/develop/ui/views/launch/icon_design_adaptive) ([@AntsyLich](https://github.com/AntsyLich)) ([`1849715`](https://github.com/mihonapp/mihon/commit/18497154183356bb0d469b27827f9f7d6b7a3130))
- MangaUpdates default score being set to -1.0 ([@AntsyLich](https://github.com/AntsyLich)) ([`99fd273`](https://github.com/mihonapp/mihon/commit/99fd2731f5d9d374700e89fa67d4d5bf611bbafa))

## [v0.16.0] - 2024-01-16
### Changed
- Branding to Mihon ([@AntsyLich](https://github.com/AntsyLich))
- Minimum supported Android version to 8 ([@AntsyLich](https://github.com/AntsyLich)) ([`dfb3091`](https://github.com/mihonapp/mihon/commit/dfb3091e380dda3e9bfb64bf5c9a685cf3a03d0e))

[unreleased]: https://github.com/mihonapp/mihon/compare/v0.21.3...main
[v0.21.3]: https://github.com/mihonapp/mihon/compare/v0.21.2...v0.21.3
[v0.21.2]: https://github.com/mihonapp/mihon/compare/v0.21.1...v0.21.2
[v0.21.1]: https://github.com/mihonapp/mihon/compare/v0.21.0...v0.21.1
[v0.21.0]: https://github.com/mihonapp/mihon/compare/v0.20.4...v0.21.0
[v0.20.4]: https://github.com/mihonapp/mihon/compare/v0.20.3...v0.20.4
[v0.20.3]: https://github.com/mihonapp/mihon/compare/v0.20.2...v0.20.3
[v0.20.2]: https://github.com/mihonapp/mihon/compare/v0.20.1...v0.20.2
[v0.20.1]: https://github.com/mihonapp/mihon/compare/v0.20.0...v0.20.1
[v0.20.0]: https://github.com/mihonapp/mihon/compare/v0.19.9...v0.20.0
[v0.19.9]: https://github.com/mihonapp/mihon/compare/v0.19.8...v0.19.9
[v0.19.8]: https://github.com/mihonapp/mihon/compare/v0.19.7...v0.19.8
[v0.19.7]: https://github.com/mihonapp/mihon/compare/v0.19.6...v0.19.7
[v0.19.6]: https://github.com/mihonapp/mihon/compare/v0.19.5...v0.19.6
[v0.19.5]: https://github.com/mihonapp/mihon/compare/v0.19.4...v0.19.5
[v0.19.4]: https://github.com/mihonapp/mihon/compare/v0.19.3...v0.19.4
[v0.19.3]: https://github.com/mihonapp/mihon/compare/v0.19.2...v0.19.3
[v0.19.2]: https://github.com/mihonapp/mihon/compare/v0.19.1...v0.19.2
[v0.19.1]: https://github.com/mihonapp/mihon/compare/v0.19.0...v0.19.1
[v0.19.0]: https://github.com/mihonapp/mihon/compare/v0.18.0...v0.19.0
[v0.18.0]: https://github.com/mihonapp/mihon/compare/v0.17.1...v0.18.0
[v0.17.1]: https://github.com/mihonapp/mihon/compare/v0.17.0...v0.17.1
[v0.17.0]: https://github.com/mihonapp/mihon/compare/v0.16.5...v0.17.0
[v0.16.5]: https://github.com/mihonapp/mihon/compare/v0.16.4...v0.16.5
[v0.16.4]: https://github.com/mihonapp/mihon/compare/v0.16.3...v0.16.4
[v0.16.3]: https://github.com/mihonapp/mihon/compare/v0.16.2...v0.16.3
[v0.16.2]: https://github.com/mihonapp/mihon/compare/v0.16.1...v0.16.2
[v0.16.1]: https://github.com/mihonapp/mihon/compare/v0.16.0...v0.16.1
[v0.16.0]: https://github.com/mihonapp/mihon/compare/a9c7cbf...v0.16.0
