package snd.komf.util

import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals

class FtsUtilsTest {

    @Test
    fun `wraps plain text in quotes`() {
        assertEquals("\"Blue Lock\"", ftsPhrase("Blue Lock"))
    }

    @Test
    fun `doubles embedded double quotes`() {
        assertEquals("\"The \"\"Perfect\"\" Girl's Diary\"", ftsPhrase("The \"Perfect\" Girl's Diary"))
    }

    @Test
    fun `titles with quotes and apostrophes match in sqlite fts5`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            connection.createStatement().use {
                it.execute("CREATE VIRTUAL TABLE titles_fts USING fts5(id UNINDEXED, title)")
            }
            val titles = listOf(
                "The \"Perfect\" Girl's Diary",
                "JoJo’s Bizarre Adventure",
                "Nue's Exorcist",
                "Blue Lock",
            )
            connection.prepareStatement("INSERT INTO titles_fts (id, title) VALUES (?, ?)").use { insert ->
                titles.forEachIndexed { index, title ->
                    insert.setInt(1, index)
                    insert.setString(2, title)
                    insert.executeUpdate()
                }
            }

            titles.forEachIndexed { index, title ->
                connection.prepareStatement("SELECT id FROM titles_fts WHERE title MATCH ?").use { query ->
                    query.setString(1, ftsPhrase(title))
                    query.executeQuery().use { rs ->
                        val ids = buildList { while (rs.next()) add(rs.getInt("id")) }
                        assertEquals(listOf(index), ids, "search for $title")
                    }
                }
            }
        }
    }
}
