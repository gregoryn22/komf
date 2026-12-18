-- Separate from the replaceable series catalog. A refresh must preserve downloaded editions.
CREATE TABLE volume_cache (
    cache_key TEXT PRIMARY KEY,
    payload TEXT NOT NULL,
    fetched_at INTEGER NOT NULL
);

CREATE TABLE volume_isbn (
    isbn TEXT NOT NULL,
    series_id INTEGER NOT NULL,
    PRIMARY KEY (isbn, series_id)
);
CREATE INDEX volume_isbn_series ON volume_isbn(series_id);
