package io.querycat

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

class QueryCatEndToEndTest {

  companion object {
    lateinit var connection: Connection
    lateinit var pageUrl: String
    lateinit var secondPageUrl: String

    @BeforeAll @JvmStatic fun setUp() {
      val tempDir = Files.createTempDirectory("querycat-test")
      tempDir.toFile().deleteOnExit()
      val html = """
        <!doctype html>
        <html>
        <head><meta charset="utf-8"><title>demo</title></head>
        <body>
          <div id="bbb">container</div>
          <p class="aaa zzz">multi class paragraph</p>
          <p class="aaa">single class paragraph</p>
          <p class="ccc">other paragraph</p>
          <a class="news-link" href="/news">新闻</a>
          <a href="https://example.com/more">more</a>
          <span id="solo">standalone</span>
        </body>
        </html>
      """.trimIndent()
      val file = tempDir.resolve("page.html")
      Files.writeString(file, html, StandardCharsets.UTF_8)
      pageUrl = file.toUri().toString() // file:///...
      val secondFile = tempDir.resolve("second-page.html")
      Files.writeString(secondFile, "<html><body><p>second</p></body></html>", StandardCharsets.UTF_8)
      secondPageUrl = secondFile.toUri().toString()

      Class.forName("io.querycat.jdbc.QueryCatDriver")
      connection = DriverManager.getConnection("jdbc:querycat:")
    }

    @AfterAll @JvmStatic fun tearDown() {
      connection.close()
    }
  }

  private fun query(sql: String, columns: Int): List<Array<String?>> =
    connection.createStatement().use { stmt ->
      stmt.executeQuery(sql).use { rs ->
        val rows = mutableListOf<Array<String?>>()
        while (rs.next()) {
          rows.add(Array(columns) { rs.getString(it + 1) })
        }
        rows
      }
    }

  @Test fun selectAllReturnsEveryElement() {
    val rows = query("SELECT tag FROM `$pageUrl`", 1)
    assertEquals(13, rows.size)
  }

  @Test fun classOrIdMatchesCssSemantics() {
    val rows = query(
      "SELECT tag, text FROM `$pageUrl` WHERE class = 'aaa' OR id = 'bbb'", 2)
    // class="aaa zzz" must match too (CSS contains semantics)
    assertEquals(3, rows.size)
    assertTrue(rows.any { it[1] == "multi class paragraph" })
    assertTrue(rows.any { it[1] == "single class paragraph" })
    assertTrue(rows.any { it[1] == "container" })
  }

  @Test fun classInMatchesAnyListedClass() {
    val rows = query("SELECT text FROM `$pageUrl` WHERE class IN ('aaa', 'ccc')", 1)
    assertEquals(3, rows.size)
  }

  @Test fun idInWorks() {
    val rows = query("SELECT tag FROM `$pageUrl` WHERE id IN ('bbb', 'solo')", 1)
    assertEquals(2, rows.size)
  }

  @Test fun unsupportedFilterFallsBackToCalcite() {
    val rows = query("SELECT tag FROM `$pageUrl` WHERE text LIKE '%paragraph'", 1)

    assertEquals(3, rows.size)
  }

  @Test fun explainShowsFilterAndProjectionPushdown() {
    val plan = query(
      "EXPLAIN PLAN FOR SELECT tag FROM `$pageUrl` WHERE id = 'bbb'", 1).single()[0]!!

    assertTrue(plan.contains("BindableTableScan"), plan)
    assertTrue(plan.contains("filters=[[=(\$2, 'bbb')]]"), plan)
    assertTrue(plan.contains("projects=[[1]]"), plan)
  }

  @Test fun chineseLiteralAndLinkExtraction() {
    val rows = query(
      "SELECT tag, text, href FROM `$pageUrl` WHERE tag = 'a' AND text = '新闻'", 3)
    assertEquals(1, rows.size)
    assertEquals("a", rows[0][0])
    assertTrue(rows[0][2]!!.endsWith("/news"), rows[0][2])
  }

  @Test fun orderByAndLimit() {
    val rows = query("SELECT tag FROM `$pageUrl` WHERE tag = 'p' ORDER BY text LIMIT 2", 1)
    assertEquals(2, rows.size)
  }

  @Test fun aggregationWorks() {
    val rows = query(
      "SELECT tag, COUNT(*) FROM `$pageUrl` GROUP BY tag HAVING COUNT(*) > 1", 2)
    // p ×3, a ×2
    assertEquals(2, rows.size)
  }

  @Test fun posReflectsDocumentOrderAndSupportsOrderBy() {
    val asc = query("SELECT pos, tag FROM `$pageUrl` WHERE tag = 'p'", 2)
    assertEquals(3, asc.size)
    // default scan order is document order, pos strictly increasing
    assertTrue(asc[0][0]!!.toInt() < asc[1][0]!!.toInt())
    assertTrue(asc[1][0]!!.toInt() < asc[2][0]!!.toInt())

    val desc = query("SELECT pos FROM `$pageUrl` WHERE tag = 'p' ORDER BY pos DESC", 1)
    assertEquals(asc[2][0], desc[0][0])
    assertEquals(asc[0][0], desc[2][0])
  }

  @Test fun setStatementsWorkLikeSessionVariables() {
    connection.createStatement().use { stmt ->
      stmt.execute("SET timeout = 30000")
      stmt.execute("SET useragent = 'querycat-test/1.0'")
      stmt.execute("SET threads = 2")
      stmt.execute("SET headers = '{\"X-Test\":\"yes\"}'")
      stmt.execute("SET cookies = '{\"session\":\"abc\"}'")
      stmt.execute("SET max_body_size = 10485760")
      stmt.execute("SET follow_redirects = true")
      stmt.execute("SET wait_for = ''")
      stmt.execute("SET wait_timeout = NULL")
      stmt.execute("SET proxy = ''") // clear, no proxy in tests
      // unknown variable surfaces as SQLException
      assertThrows(SQLException::class.java) { stmt.execute("SET bogus = 'x'") }
    }
    // queries still work after SET (cache was cleared, page re-fetched)
    val rows = query("SELECT tag FROM `$pageUrl` WHERE id = 'bbb'", 1)
    assertEquals(1, rows.size)
  }

  @Test fun explicitHasClassFunctionIsAvailable() {
    val rows = query("SELECT text FROM `$pageUrl` WHERE has_class(class, 'zzz')", 1)
    assertEquals(1, rows.size)
    assertEquals("multi class paragraph", rows[0][0])
  }

  @Test fun threadLimitSupportsMultiPageQueries() {
    connection.createStatement().use { it.execute("SET threads = 2") }

    val rows = query(
      "SELECT COUNT(*) FROM `$pageUrl` a JOIN `$secondPageUrl` b ON a.tag = b.tag", 1)
    assertTrue(rows.single()[0]!!.toInt() > 0)
  }

  @Test fun cacheCanBeRefreshedClearedAndDisabled() {
    val file = Files.createTempFile("querycat-cache", ".html")
    file.toFile().deleteOnExit()
    val url = file.toUri().toString()
    fun writeTitle(title: String) {
      Files.writeString(file, "<html><head><title>$title</title></head></html>")
    }
    fun readTitle(conn: Connection): String =
      conn.createStatement().use { statement ->
        statement.executeQuery("SELECT text FROM `$url` WHERE tag = 'title'").use { result ->
          assertTrue(result.next())
          result.getString(1)
        }
      }

    DriverManager.getConnection("jdbc:querycat:").use { conn ->
      writeTitle("one")
      assertEquals("one", readTitle(conn))
      writeTitle("two")
      assertEquals("one", readTitle(conn))

      conn.createStatement().use { it.execute("REFRESH `$url`") }
      assertEquals("two", readTitle(conn))
      writeTitle("three")
      conn.createStatement().use { it.execute("CLEAR CACHE") }
      assertEquals("three", readTitle(conn))

      conn.createStatement().use { it.execute("SET cache_ttl = 0") }
      writeTitle("four")
      assertEquals("four", readTitle(conn))
      writeTitle("five")
      assertEquals("five", readTitle(conn))

      conn.prepareStatement("SELECT text FROM `$url` WHERE tag = 'title'").use { statement ->
        assertEquals("five", statement.executeQuery().use { result ->
          assertTrue(result.next())
          result.getString(1)
        })
        writeTitle("six")
        assertEquals("six", statement.executeQuery().use { result ->
          assertTrue(result.next())
          result.getString(1)
        })
      }

      conn.createStatement().use { it.execute("SET cache_ttl = NULL") }
      assertEquals("six", readTitle(conn))
      writeTitle("seven")
      assertEquals("six", readTitle(conn))

      conn.createStatement().use { it.execute("SET cache_ttl = 1") }
      assertEquals("seven", readTitle(conn))
      writeTitle("eight")
      assertEquals("seven", readTitle(conn))
      Thread.sleep(1_100)
      assertEquals("eight", readTitle(conn))
    }
  }
}
