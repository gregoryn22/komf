package snd.komf.util

/**
 * Wraps [text] as an SQLite FTS5 phrase string so it is matched literally.
 *
 * Inside an FTS5 string a double quote must be escaped by doubling it; otherwise a title
 * such as `The "Perfect" Girl's Diary` ends the phrase early and the query fails with
 * `fts5: syntax error`.
 */
fun ftsPhrase(text: String): String = "\"${text.replace("\"", "\"\"")}\""
