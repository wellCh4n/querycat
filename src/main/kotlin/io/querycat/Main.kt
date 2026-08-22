package io.querycat

import org.jline.reader.EndOfFileException
import org.jline.reader.LineReaderBuilder
import org.jline.reader.UserInterruptException
import org.jline.terminal.TerminalBuilder

import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Statement
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadFactory
import kotlin.system.exitProcess

/**
 * Command-line entry point.
 *
 * ```
 *   querycat "SELECT tag, text FROM `https://www.baidu.com` WHERE tag = 'a'"
 *   querycat            # interactive REPL, statements end with ';'
 *   querycat --full ... # do not truncate long cells
 * ```
 */
object Main {

  private const val MAX_CELL_WIDTH = 60
  private val CONTROL_STATEMENT =
    Regex("(?is)^\\s*(?:SET\\b|CLEAR\\s+CACHE\\b|REFRESH\\b).*")
  private val QUERY_THREAD_FACTORY: ThreadFactory =
    Thread.ofVirtual().name("querycat-query-", 0).factory()

  @JvmStatic
  fun main(args: Array<String>) {
    Class.forName("io.querycat.jdbc.QueryCatDriver")
    val full = args.contains("--full")
    val sql = args.filter { it != "--full" }.joinToString(" ").trim()

    DriverManager.getConnection("jdbc:querycat:").use { conn ->
      if (sql.isNotEmpty()) {
        try {
          run(conn, sql, full)
        } catch (e: SQLException) {
          System.err.println("Error: ${rootMessage(e)}")
          exitProcess(1)
        }
      } else {
        repl(conn, full)
      }
    }
    // The Obscura child process and WebSocket threads may keep the JVM
    // alive; exit explicitly so the shutdown hook cleans them up.
    exitProcess(0)
  }

  private fun repl(conn: Connection, full: Boolean) {
    println("querycat — SQL over web pages. End statements with ';'. Type 'exit;' to quit.")
    TerminalBuilder.builder().system(true).build().use { terminal ->
      val reader = LineReaderBuilder.builder()
        .appName("querycat")
        .terminal(terminal)
        .build()
      val buffer = StringBuilder()
      while (true) {
        val prompt = if (buffer.isEmpty()) "querycat> " else "       -> "
        val line = try {
          reader.readLine(prompt)
        } catch (_: UserInterruptException) {
          buffer.setLength(0)
          continue
        } catch (_: EndOfFileException) {
          return
        }

        buffer.append(line).append('\n')
        if (line.trim().endsWith(";")) {
          val sql = buffer.toString().trim()
          buffer.setLength(0)
          val bare = sql.replace(Regex(";+\\s*$"), "").trim()
          if (bare.equals("exit", ignoreCase = true) || bare.equals("quit", ignoreCase = true)) {
            return
          }
          if (bare.isNotEmpty()) {
            try {
              run(conn, sql, full)
            } catch (e: SQLException) {
              System.err.println("Error: ${rootMessage(e)}")
            }
          }
        }
      }
    }
  }

  private fun run(conn: Connection, sql: String, full: Boolean) {
    runOnVirtualThread { execute(conn, sql, full) }
  }

  internal fun <T> runOnVirtualThread(block: () -> T): T {
    val task = FutureTask(Callable { block() })
    QUERY_THREAD_FACTORY.newThread(task).start()
    return try {
      task.get()
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      throw e
    } catch (e: ExecutionException) {
      throw e.cause ?: e
    }
  }

  private fun execute(conn: Connection, sql: String, full: Boolean) {
    val start = System.nanoTime()
    conn.createStatement().use { stmt ->
      if (sql.matches(CONTROL_STATEMENT)) {
        stmt.execute(sql)
        println("OK")
        return
      }
      if (stmt.execute(sql)) {
        stmt.resultSet.use { rs ->
          val rows = printResultSet(rs, full)
          val millis = (System.nanoTime() - start) / 1_000_000
          println("$rows row${if (rows == 1) "" else "s"} ($millis ms)")
        }
      } else {
        println("OK, ${stmt.updateCount} rows affected")
      }
    }
  }

  private fun printResultSet(rs: ResultSet, full: Boolean): Int {
    val meta = rs.metaData
    val columns = meta.columnCount
    val header = Array(columns) { meta.getColumnLabel(it + 1) }
    val rows = mutableListOf<Array<String>>()
    while (rs.next()) {
      rows.add(Array(columns) { cell(rs.getString(it + 1), full) })
    }

    val widths = IntArray(columns) { displayWidth(header[it]) }
    for (row in rows) {
      for (i in 0 until columns) {
        widths[i] = maxOf(widths[i], displayWidth(row[i]))
      }
    }

    printSeparator(widths)
    printRow(header, widths)
    printSeparator(widths)
    rows.forEach { printRow(it, widths) }
    printSeparator(widths)
    return rows.size
  }

  private fun cell(value: String?, full: Boolean): String {
    if (value == null) {
      return "NULL"
    }
    val s = value.replace(Regex("\\s+"), " ").trim()
    if (!full && displayWidth(s) > MAX_CELL_WIDTH) {
      val sb = StringBuilder()
      var width = 0
      var i = 0
      while (i < s.length && width < MAX_CELL_WIDTH - 1) {
        val cp = s.codePointAt(i)
        sb.appendCodePoint(cp)
        width += codePointWidth(cp)
        i += Character.charCount(cp)
      }
      return "$sb…"
    }
    return s
  }

  private fun printRow(cells: Array<String>, widths: IntArray) {
    val sb = StringBuilder("|")
    for (i in cells.indices) {
      sb.append(' ').append(cells[i])
      sb.append(" ".repeat(widths[i] - displayWidth(cells[i]))).append(" |")
    }
    println(sb)
  }

  private fun printSeparator(widths: IntArray) {
    val sb = StringBuilder("+")
    widths.forEach { sb.append("-".repeat(it + 2)).append('+') }
    println(sb)
  }

  /** Display width where CJK characters count as two columns. */
  private fun displayWidth(s: String?): Int {
    if (s == null) {
      return 0
    }
    var width = 0
    var i = 0
    while (i < s.length) {
      val cp = s.codePointAt(i)
      width += codePointWidth(cp)
      i += Character.charCount(cp)
    }
    return width
  }

  private fun codePointWidth(cp: Int): Int =
    when (cp) {
      in 0x1100..0x115F,
      in 0x2E80..0xA4CF,
      in 0xAC00..0xD7A3,
      in 0xF900..0xFAFF,
      in 0xFE30..0xFE4F,
      in 0xFF00..0xFF60,
      in 0xFFE0..0xFFE6,
      in 0x20000..0x3FFFD -> 2
      else -> 1
    }

  private fun rootMessage(t: Throwable): String {
    var cause: Throwable = t
    while (cause.cause != null && cause.cause !== cause) {
      cause = cause.cause!!
    }
    return cause.message ?: t.toString()
  }
}
