CREATE TABLE categories(
    _id INTEGER NOT NULL PRIMARY KEY,
    name TEXT NOT NULL,
    sort INTEGER NOT NULL,
    flags INTEGER NOT NULL,
    content_type INTEGER NOT NULL DEFAULT 0
);
--;;
CREATE TABLE chapters(
    _id INTEGER NOT NULL PRIMARY KEY,
    manga_id INTEGER NOT NULL,
    url TEXT NOT NULL,
    name TEXT NOT NULL,
    scanlator TEXT,
    read INTEGER NOT NULL,
    bookmark INTEGER NOT NULL,
    last_page_read INTEGER NOT NULL,
    chapter_number REAL NOT NULL,
    source_order INTEGER NOT NULL,
    date_fetch INTEGER NOT NULL,
    date_upload INTEGER NOT NULL,
    last_modified_at INTEGER NOT NULL DEFAULT 0,
    version INTEGER NOT NULL DEFAULT 0,
    is_syncing INTEGER NOT NULL DEFAULT 0,
    memo BLOB NOT NULL DEFAULT '{}',
    FOREIGN KEY(manga_id) REFERENCES mangas (_id)
    ON DELETE CASCADE
);
--;;
CREATE TABLE excluded_scanlators(
    manga_id INTEGER NOT NULL,
    scanlator TEXT NOT NULL,
    FOREIGN KEY(manga_id) REFERENCES mangas (_id)
    ON DELETE CASCADE
);
--;;
CREATE TABLE extension_store(
    index_url TEXT NOT NULL PRIMARY KEY,
    name TEXT NOT NULL,
    badge_label TEXT NOT NULL,
    signing_key TEXT NOT NULL,
    contact_website TEXT NOT NULL,
    contact_discord TEXT,
    is_legacy INTEGER NOT NULL,
    is_novel INTEGER NOT NULL DEFAULT 0,
    extension_list_url TEXT
);
--;;
CREATE TABLE history(
    _id INTEGER NOT NULL PRIMARY KEY,
    chapter_id INTEGER NOT NULL UNIQUE,
    last_read INTEGER,
    time_read INTEGER NOT NULL,
    FOREIGN KEY(chapter_id) REFERENCES chapters (_id)
    ON DELETE CASCADE
);
--;;
CREATE TABLE manga_sync(
    _id INTEGER NOT NULL PRIMARY KEY,
    manga_id INTEGER NOT NULL,
    sync_id INTEGER NOT NULL,
    remote_id INTEGER NOT NULL,
    library_id INTEGER,
    title TEXT NOT NULL,
    last_chapter_read REAL NOT NULL,
    total_chapters INTEGER NOT NULL,
    status INTEGER NOT NULL,
    score REAL NOT NULL,
    remote_url TEXT NOT NULL,
    start_date INTEGER NOT NULL,
    finish_date INTEGER NOT NULL,
    private INTEGER DEFAULT 0 NOT NULL,
    UNIQUE (manga_id, sync_id) ON CONFLICT REPLACE,
    FOREIGN KEY(manga_id) REFERENCES mangas (_id)
    ON DELETE CASCADE
);
--;;
CREATE TABLE mangas(
    _id INTEGER NOT NULL PRIMARY KEY,
    source INTEGER NOT NULL,
    url TEXT NOT NULL,
    artist TEXT,
    author TEXT,
    description TEXT,
    genre TEXT,
    title TEXT NOT NULL,
    alternative_titles TEXT,
    status INTEGER NOT NULL,
    thumbnail_url TEXT,
    favorite INTEGER NOT NULL,
    last_update INTEGER,
    next_update INTEGER,
    initialized INTEGER NOT NULL,
    viewer INTEGER NOT NULL,
    chapter_flags INTEGER NOT NULL,
    cover_last_modified INTEGER NOT NULL,
    date_added INTEGER NOT NULL,
    update_strategy INTEGER NOT NULL DEFAULT 0,
    calculate_interval INTEGER DEFAULT 0 NOT NULL,
    last_modified_at INTEGER NOT NULL DEFAULT 0,
    favorite_modified_at INTEGER,
    version INTEGER NOT NULL DEFAULT 0,
    is_syncing INTEGER NOT NULL DEFAULT 0,
    notes TEXT NOT NULL DEFAULT "",
    is_novel INTEGER NOT NULL DEFAULT 0,
    -- Aggregate columns (maintained by triggers on chapters/history/mangas_categories)
    total_count INTEGER NOT NULL DEFAULT 0,
    read_count INTEGER NOT NULL DEFAULT 0,
    latest_upload INTEGER NOT NULL DEFAULT 0,
    chapter_fetched_at INTEGER NOT NULL DEFAULT 0,
    last_read INTEGER NOT NULL DEFAULT 0,
    bookmark_count INTEGER NOT NULL DEFAULT 0,
    memo BLOB NOT NULL DEFAULT '{}'
);
--;;
CREATE TABLE mangas_categories(
    _id INTEGER NOT NULL PRIMARY KEY,
    manga_id INTEGER NOT NULL,
    category_id INTEGER NOT NULL,
    FOREIGN KEY(category_id) REFERENCES categories (_id)
    ON DELETE CASCADE,
    FOREIGN KEY(manga_id) REFERENCES mangas (_id)
    ON DELETE CASCADE
);
--;;
CREATE TABLE sources(
    _id INTEGER NOT NULL PRIMARY KEY,
    lang TEXT NOT NULL,
    name TEXT NOT NULL,
    is_novel INTEGER NOT NULL DEFAULT 0,
    is_js INTEGER NOT NULL DEFAULT 0
);
--;;
INSERT OR IGNORE INTO categories(_id, name, sort, flags, content_type) VALUES (0, "", -1, 0, 0);
--;;
CREATE TRIGGER IF NOT EXISTS system_category_delete_trigger BEFORE DELETE
ON categories
BEGIN SELECT CASE
    WHEN old._id <= 0 THEN
        RAISE(ABORT, "System category can't be deleted")
    END;
END;
--;;
CREATE INDEX chapters_library_aggregate_index ON chapters(manga_id, read, bookmark, date_upload, date_fetch);
--;;
CREATE INDEX chapters_manga_scanlator_index ON chapters(manga_id, scanlator);
--;;
CREATE INDEX chapters_read_progress_index ON chapters(manga_id, read, last_page_read) WHERE read = 1 OR last_page_read != 0;
--;;
CREATE INDEX chapters_url_index ON chapters(url);
--;;
CREATE TRIGGER update_last_modified_at_chapters
AFTER UPDATE ON chapters
FOR EACH ROW
BEGIN
  UPDATE chapters
  SET last_modified_at = strftime('%s', 'now')
  WHERE _id = new._id;
END;
--;;
CREATE TRIGGER update_chapter_and_manga_version AFTER UPDATE ON chapters
WHEN new.is_syncing = 0 AND (
    new.read != old.read OR
    new.bookmark != old.bookmark OR
    new.last_page_read != old.last_page_read
)
BEGIN
    -- Update the chapter version
    UPDATE chapters SET version = version + 1
    WHERE _id = new._id;
    -- Update the manga version
    UPDATE mangas SET version = version + 1
    WHERE _id = new.manga_id AND (SELECT is_syncing FROM mangas WHERE _id = new.manga_id) = 0;
END;
--;;
CREATE TRIGGER manga_agg_chapter_insert
AFTER INSERT ON chapters
WHEN (SELECT favorite FROM mangas WHERE _id = new.manga_id) = 1
AND NOT EXISTS (
    SELECT 1 FROM excluded_scanlators
    WHERE manga_id = new.manga_id AND scanlator = new.scanlator
)
BEGIN
    UPDATE mangas SET
        total_count = total_count + 1,
        read_count = read_count + new.read,
        bookmark_count = bookmark_count + new.bookmark,
        latest_upload = max(latest_upload, new.date_upload),
        chapter_fetched_at = max(chapter_fetched_at, new.date_fetch)
    WHERE _id = new.manga_id;
END;
--;;
CREATE TRIGGER manga_agg_chapter_update
AFTER UPDATE OF read, bookmark ON chapters
WHEN (SELECT favorite FROM mangas WHERE _id = new.manga_id) = 1
AND NOT EXISTS (
    SELECT 1 FROM excluded_scanlators
    WHERE manga_id = new.manga_id AND scanlator = new.scanlator
)
BEGIN
    UPDATE mangas SET
        read_count = read_count + (new.read - old.read),
        bookmark_count = bookmark_count + (new.bookmark - old.bookmark)
    WHERE _id = new.manga_id;
END;
--;;
CREATE TRIGGER manga_agg_chapter_delete
AFTER DELETE ON chapters
WHEN (SELECT favorite FROM mangas WHERE _id = old.manga_id) = 1
AND (SELECT is_syncing FROM mangas WHERE _id = old.manga_id) = 0
BEGIN
    UPDATE mangas SET
        total_count = coalesce((
            SELECT count(*) FROM chapters
            LEFT JOIN excluded_scanlators ON chapters.manga_id = excluded_scanlators.manga_id
                AND chapters.scanlator = excluded_scanlators.scanlator
            WHERE chapters.manga_id = old.manga_id AND excluded_scanlators.scanlator IS NULL
        ), 0),
        read_count = coalesce((
            SELECT sum(read) FROM chapters
            LEFT JOIN excluded_scanlators ON chapters.manga_id = excluded_scanlators.manga_id
                AND chapters.scanlator = excluded_scanlators.scanlator
            WHERE chapters.manga_id = old.manga_id AND excluded_scanlators.scanlator IS NULL
        ), 0),
        bookmark_count = coalesce((
            SELECT sum(bookmark) FROM chapters
            LEFT JOIN excluded_scanlators ON chapters.manga_id = excluded_scanlators.manga_id
                AND chapters.scanlator = excluded_scanlators.scanlator
            WHERE chapters.manga_id = old.manga_id AND excluded_scanlators.scanlator IS NULL
        ), 0),
        latest_upload = coalesce((
            SELECT max(date_upload) FROM chapters
            LEFT JOIN excluded_scanlators ON chapters.manga_id = excluded_scanlators.manga_id
                AND chapters.scanlator = excluded_scanlators.scanlator
            WHERE chapters.manga_id = old.manga_id AND excluded_scanlators.scanlator IS NULL
        ), 0),
        chapter_fetched_at = coalesce((
            SELECT max(date_fetch) FROM chapters
            LEFT JOIN excluded_scanlators ON chapters.manga_id = excluded_scanlators.manga_id
                AND chapters.scanlator = excluded_scanlators.scanlator
            WHERE chapters.manga_id = old.manga_id AND excluded_scanlators.scanlator IS NULL
        ), 0)
    WHERE _id = old.manga_id;
END;
--;;
CREATE INDEX excluded_scanlators_manga_id_index ON excluded_scanlators(manga_id);
--;;
CREATE INDEX excluded_scanlators_manga_scanlator_index ON excluded_scanlators(manga_id, scanlator);
--;;
CREATE INDEX idx_excluded_scanlators_scanlator ON excluded_scanlators(scanlator);
--;;
CREATE INDEX history_history_chapter_id_index ON history(chapter_id);
--;;
CREATE INDEX history_chapter_last_read_index ON history(chapter_id, last_read);
--;;
CREATE INDEX idx_history_last_read ON history(last_read);
--;;
CREATE TRIGGER manga_agg_history_upsert
AFTER INSERT ON history
BEGIN
    UPDATE mangas SET
        last_read = max(last_read, ifnull(CAST(new.last_read AS INTEGER), 0))
    WHERE _id = (SELECT manga_id FROM chapters WHERE _id = new.chapter_id)
    AND favorite = 1;
END;
--;;
CREATE TRIGGER manga_agg_history_update
AFTER UPDATE OF last_read ON history
BEGIN
    UPDATE mangas SET
        last_read = max(last_read, ifnull(CAST(new.last_read AS INTEGER), 0))
    WHERE _id = (SELECT manga_id FROM chapters WHERE _id = new.chapter_id)
    AND favorite = 1;
END;
--;;
CREATE INDEX idx_manga_sync_manga_id ON manga_sync(manga_id);
--;;
CREATE INDEX library_favorite_index ON mangas(favorite) WHERE favorite = 1;
--;;
CREATE INDEX mangas_url_index ON mangas(url);
--;;
CREATE INDEX idx_mangas_source ON mangas(source);
--;;
CREATE INDEX idx_mangas_source_url ON mangas(source, url);
--;;
CREATE INDEX idx_mangas_library_is_novel ON mangas(is_novel) WHERE favorite = 1;
--;;
CREATE TRIGGER update_last_favorited_at_mangas
AFTER UPDATE OF favorite ON mangas
BEGIN
  UPDATE mangas
  SET favorite_modified_at = strftime('%s', 'now')
  WHERE _id = new._id;
END;
--;;
CREATE TRIGGER update_last_modified_at_mangas
AFTER UPDATE ON mangas
FOR EACH ROW
BEGIN
  UPDATE mangas
  SET last_modified_at = strftime('%s', 'now')
  WHERE _id = new._id;
END;
--;;
CREATE TRIGGER update_manga_version AFTER UPDATE ON mangas
BEGIN
    UPDATE mangas SET version = version + 1
    WHERE _id = new._id AND new.is_syncing = 0 AND (
        new.url != old.url OR
        new.description != old.description OR
        new.favorite != old.favorite
    );
END;
--;;
CREATE INDEX mangas_categories_manga_category_index ON mangas_categories(manga_id, category_id);
--;;
CREATE INDEX idx_mangas_categories_manga_id ON mangas_categories(manga_id);
--;;
CREATE INDEX idx_mangas_categories_category_id ON mangas_categories(category_id);
--;;
CREATE TRIGGER insert_manga_category_update_version AFTER INSERT ON mangas_categories
BEGIN
    UPDATE mangas
    SET version = version + 1
    WHERE _id = new.manga_id AND (SELECT is_syncing FROM mangas WHERE _id = new.manga_id) = 0;
END;
--;;
CREATE INDEX IF NOT EXISTS chapters_updates_read_idx ON chapters(read, date_fetch DESC, manga_id, date_upload);
--;;
CREATE INDEX IF NOT EXISTS chapters_updates_all_idx ON chapters(date_fetch DESC, manga_id, date_upload);
--;;
CREATE INDEX IF NOT EXISTS idx_library_page_title ON mangas(is_novel, title COLLATE NOCASE) WHERE favorite = 1;
--;;
CREATE INDEX IF NOT EXISTS idx_library_page_last_read ON mangas(is_novel, last_read) WHERE favorite = 1;
--;;
CREATE INDEX IF NOT EXISTS idx_library_page_last_update ON mangas(is_novel, coalesce(last_update, 0)) WHERE favorite = 1;
--;;
CREATE INDEX IF NOT EXISTS idx_library_page_unread_asc ON mangas(is_novel, CASE WHEN (total_count - read_count) = 0 THEN 9223372036854775807 ELSE (total_count - read_count) END) WHERE favorite = 1;
--;;
CREATE INDEX IF NOT EXISTS idx_library_page_unread_desc ON mangas(is_novel, CASE WHEN (total_count - read_count) = 0 THEN -1 ELSE (total_count - read_count) END) WHERE favorite = 1;
--;;
CREATE INDEX IF NOT EXISTS idx_library_page_total ON mangas(is_novel, total_count) WHERE favorite = 1;
--;;
CREATE INDEX IF NOT EXISTS idx_library_page_latest_upload ON mangas(is_novel, latest_upload) WHERE favorite = 1;
--;;
CREATE INDEX IF NOT EXISTS idx_library_page_fetched_at ON mangas(is_novel, chapter_fetched_at) WHERE favorite = 1;
--;;
CREATE INDEX IF NOT EXISTS idx_library_page_date_added ON mangas(is_novel, date_added) WHERE favorite = 1;
