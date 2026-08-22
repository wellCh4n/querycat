package io.querycat.jdbc

import io.querycat.PageFunctions
import io.querycat.SqlRewriter
import io.querycat.WebSchema

import org.apache.calcite.jdbc.CalciteConnection
import org.apache.calcite.schema.impl.ScalarFunctionImpl

import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.Driver
import java.sql.DriverManager
import java.sql.DriverPropertyInfo
import java.sql.SQLException
import java.sql.SQLFeatureNotSupportedException
import java.sql.Statement
import java.util.Properties
import java.util.logging.Logger
import java.util.regex.Pattern

/**
 * JDBC driver for querying web pages with SQL.
 *
 * URL: `jdbc:querycat:`. Wraps a Calcite in-memory connection whose default
 * schema resolves URL-shaped table names to web pages, and rewrites incoming
 * SQL (via [SqlRewriter]) so that CSS-style `class` predicates and MySQL-style
 * `SET` session variables work.
 */
class QueryCatDriver : Driver {

  companion object {
    const val URL_PREFIX = "jdbc:querycat:"

    init {
      // Calcite defaults to ISO-8859-1 literals; switch to UTF-16LE so that
      // non-Latin (e.g. Chinese) string literals work in queries.
      setIfAbsent("saffron.default.charset", "UTF-16LE")
      setIfAbsent("saffron.default.nationalcharset", "UTF-16LE")
      setIfAbsent("saffron.default.collation.name", "UTF-16LE\$en_US")
      Class.forName("org.apache.calcite.jdbc.Driver")
      DriverManager.registerDriver(QueryCatDriver())
    }

    private fun setIfAbsent(key: String, value: String) {
      if (System.getProperty(key) == null) {
        System.setProperty(key, value)
      }
    }
  }

  override fun connect(url: String?, info: Properties?): Connection? {
    if (!acceptsURL(url)) {
      return null
    }
    val props = Properties()
    info?.let { props.putAll(it) }
    props.setProperty("lex", "JAVA")
    props.setProperty("conformance", "LENIENT")
    val calcite = DriverManager.getConnection("jdbc:calcite:", props)
    val calciteConnection = calcite.unwrap(CalciteConnection::class.java)
    val root = calciteConnection.rootSchema
    val webSchema = WebSchema()
    val web = root.add("web", webSchema)
    val hasClass = ScalarFunctionImpl.create(PageFunctions::class.java, "hasClass")
    for (schema in listOf(root, web)) {
      schema.add("HAS_CLASS", hasClass)
      schema.add("has_class", hasClass)
    }
    calciteConnection.schema = "web"
    return RewritingHandler.wrapConnection(calcite, webSchema)
  }

  override fun acceptsURL(url: String?): Boolean =
    url != null && url.startsWith(URL_PREFIX)

  override fun getPropertyInfo(url: String?, info: Properties?): Array<DriverPropertyInfo> =
    emptyArray()

  override fun getMajorVersion(): Int = 0

  override fun getMinorVersion(): Int = 1

  override fun jdbcCompliant(): Boolean = false

  override fun getParentLogger(): Logger =
    throw SQLFeatureNotSupportedException()

  /**
   * Dynamic proxy that rewrites the SQL argument of Connection/Statement
   * methods (`prepareStatement`, `execute`, `executeQuery`, ...) before
   * delegating to the underlying Calcite objects.
   */
  private class RewritingHandler(
    private val target: Any,
    private val webSchema: WebSchema,
  ) : InvocationHandler {

    companion object {
      private val SQL_METHODS = setOf(
        "prepareStatement", "prepareCall", "nativeSQL",
        "execute", "executeQuery", "executeUpdate", "executeLargeUpdate",
        "addBatch")

      private val PREFETCH_METHODS = SQL_METHODS - "nativeSQL"

      /** URL-shaped table names in rewritten SQL, e.g. `` `https://...` ``. */
      private val URL_TABLE: Pattern =
        Pattern.compile("`((?:https?://|file:)[^`]+)`")

      /** MySQL-style session variables: `SET key = 'value'`. */
      private val SET_STATEMENT: Pattern =
        Pattern.compile("(?is)^\\s*SET\\s+(\\w+)\\s*=\\s*(?:'([^']*)'|([^\\s;']+))\\s*;?\\s*$")

      fun wrapConnection(connection: Connection, webSchema: WebSchema): Connection =
        Proxy.newProxyInstance(
          QueryCatDriver::class.java.classLoader,
          arrayOf(Connection::class.java),
          RewritingHandler(connection, webSchema)) as Connection
    }

    private fun wrapStatement(statement: Statement): Statement =
      Proxy.newProxyInstance(
        QueryCatDriver::class.java.classLoader,
        arrayOf(Statement::class.java),
        RewritingHandler(statement, webSchema)) as Statement

    override fun invoke(proxy: Any, method: Method, args: Array<Any?>?): Any? {
      if (args != null && args.isNotEmpty() && args[0] is String
        && method.name in SQL_METHODS) {
        val sql = args[0] as String
        val set = SET_STATEMENT.matcher(sql)
        if (set.matches()) {
          try {
            webSchema.options.set(set.group(1), set.group(2) ?: set.group(3))
          } catch (e: IllegalArgumentException) {
            throw SQLException(e.message, e)
          }
          // options changed: cached pages must be re-fetched
          webSchema.clearCache()
          args[0] = "VALUES 1" // harmless statement so JDBC semantics hold
        } else {
          val rewritten = SqlRewriter.rewrite(sql)
          // Calcite snapshots the schema per query and only sees enumerated
          // table names, so URL tables must be registered before execution.
          val m = URL_TABLE.matcher(rewritten)
          val urls = linkedSetOf<String>()
          while (m.find()) {
            val table = m.group(1)
            urls.add(table)
            webSchema.getTable(table)
          }
          if (method.name in PREFETCH_METHODS && urls.size > 1
            && webSchema.options.threads > 1
            && !rewritten.trimStart().startsWith("EXPLAIN", ignoreCase = true)) {
            try {
              webSchema.prefetch(urls)
            } catch (e: Exception) {
              throw SQLException(e.message, e)
            }
          }
          args[0] = rewritten
        }
      }
      val result = try {
        if (args == null) method.invoke(target) else method.invoke(target, *args)
      } catch (e: InvocationTargetException) {
        throw e.cause ?: e
      }
      if (result is Statement && method.name == "createStatement") {
        return wrapStatement(result)
      }
      return result
    }
  }
}
