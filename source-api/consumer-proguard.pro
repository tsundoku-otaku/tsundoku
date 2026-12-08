-keep class eu.kanade.tachiyomi.source.model.** { public protected *; }
-keep class eu.kanade.tachiyomi.source.online.** { public protected *; }
-keep class eu.kanade.tachiyomi.source.** extends eu.kanade.tachiyomi.source.Source { public protected *; }

-keep,allowoptimization class eu.kanade.tachiyomi.util.JsoupExtensionsKt { public protected *; }

# Fork additions that novel extensions link against
-keep class eu.kanade.tachiyomi.source.Source { public protected *; }
-keep class eu.kanade.tachiyomi.source.NovelSourceKt { public protected *; }
-keep class eu.kanade.tachiyomi.source.RateLimited { public protected *; }
-keep class eu.kanade.tachiyomi.source.SourceTracker { public protected *; }
-keep class eu.kanade.tachiyomi.source.SourceTrackerKt { public protected *; }
-keep class eu.kanade.tachiyomi.source.UnmeteredSource
