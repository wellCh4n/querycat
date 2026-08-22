package io.querycat

import io.querycat.fetch.HttpFetcher
import io.querycat.fetch.ObscuraFetcher

import org.apache.calcite.DataContext
import org.apache.calcite.linq4j.Enumerable
import org.apache.calcite.linq4j.Linq4j
import org.apache.calcite.rel.type.RelDataType
import org.apache.calcite.rel.type.RelDataTypeFactory
import org.apache.calcite.rex.RexCall
import org.apache.calcite.rex.RexInputRef
import org.apache.calcite.rex.RexLiteral
import org.apache.calcite.rex.RexNode
import org.apache.calcite.rex.RexUnknownAs
import org.apache.calcite.schema.ProjectableFilterableTable
import org.apache.calcite.schema.impl.AbstractTable
import org.apache.calcite.sql.SqlKind
import org.apache.calcite.sql.type.SqlTypeName
import org.apache.calcite.util.NlsString
import org.apache.calcite.util.Sarg
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private typealias ElementPredicate = (Int, Element) -> Boolean

/**
 * A web page exposed as a table: one row per HTML element, in document order.
 *
 * Columns: pos (1-based document-order index, INTEGER), then tag, id, class,
 * name, text, href, src, html — VARCHAR, absent attributes are NULL.
 */
class PageTable(
  private val url: String,
  private val options: FetchOptions,
) : AbstractTable(), ProjectableFilterableTable {

  companion object {
    val COLUMNS = arrayOf("pos", "tag", "id", "class", "name", "text", "href", "src", "html")
  }

  @Volatile private var document: Document? = null
  @Volatile private var loadedAtNanos: Long = 0
  private val loadLock = ReentrantLock()

  override fun getRowType(typeFactory: RelDataTypeFactory): RelDataType {
    val varchar = typeFactory.createTypeWithNullability(
      typeFactory.createSqlType(SqlTypeName.VARCHAR), true)
    val builder = typeFactory.builder()
    builder.add("pos", typeFactory.createSqlType(SqlTypeName.INTEGER))
    COLUMNS.filter { it != "pos" }.forEach { builder.add(it, varchar) }
    return builder.build()
  }

  override fun scan(
    root: DataContext,
    filters: MutableList<RexNode>,
    projects: IntArray?,
  ): Enumerable<Array<Any?>> {
    val predicates = mutableListOf<ElementPredicate>()
    val iterator = filters.iterator()
    while (iterator.hasNext()) {
      compilePredicate(iterator.next())?.let { predicate ->
        predicates.add(predicate)
        iterator.remove()
      }
    }

    val elements = loadDocument().allElements
    val projectedColumns = projects?.copyOf() ?: COLUMNS.indices.toList().toIntArray()
    val rows = Iterable {
      elements.asSequence()
        .withIndex()
        .filter { indexed ->
          predicates.all { predicate -> predicate(indexed.index + 1, indexed.value) }
        }
        .map { indexed ->
          Array<Any?>(projectedColumns.size) { column ->
            columnValue(projectedColumns[column], indexed.index + 1, indexed.value)
          }
        }
        .iterator()
    }
    return Linq4j.asEnumerable(rows)
  }

  /** Loads this page ahead of Calcite's scan. Used for bounded parallel fetches. */
  internal fun prefetch() {
    loadDocument()
  }

  /** Invalidates this table once at a statement boundary when its TTL elapsed. */
  internal fun invalidateIfExpired(ttlSeconds: Long, nowNanos: Long) = loadLock.withLock {
    if (document == null) {
      return@withLock
    }
    val expired = ttlSeconds == 0L ||
      (nowNanos - loadedAtNanos) / 1_000_000_000L >= ttlSeconds
    if (expired) {
      document = null
      loadedAtNanos = 0
    }
  }

  internal fun invalidate() = loadLock.withLock {
    document = null
    loadedAtNanos = 0
  }

  private fun loadDocument(): Document = loadLock.withLock {
    document?.let { return it }
    val doc = try {
      val fetcher = if (options.render == "browser") ObscuraFetcher() else HttpFetcher()
      fetcher.fetch(url, options)
    } catch (e: Exception) {
      throw RuntimeException("Failed to fetch $url: ${e.message}", e)
    }
    document = doc
    loadedAtNanos = System.nanoTime()
    doc
  }

  private fun columnValue(column: Int, pos: Int, element: Element): Any? =
    when (column) {
      0 -> pos
      1 -> element.tagName()
      2 -> attrOrNull(element, "id")
      3 -> attrOrNull(element, "class")
      4 -> attrOrNull(element, "name")
      5 -> element.text().ifEmpty { null }
      6 -> linkOrNull(element, "href")
      7 -> linkOrNull(element, "src")
      8 -> element.outerHtml()
      else -> throw IndexOutOfBoundsException("Unknown page column index: $column")
    }

  private fun compilePredicate(node: RexNode): ElementPredicate? {
    val call = node as? RexCall ?: return null
    return when (call.kind) {
      SqlKind.AND -> combine(call.operands, all = true)
      SqlKind.OR -> combine(call.operands, all = false)
      SqlKind.EQUALS,
      SqlKind.NOT_EQUALS,
      SqlKind.LESS_THAN,
      SqlKind.LESS_THAN_OR_EQUAL,
      SqlKind.GREATER_THAN,
      SqlKind.GREATER_THAN_OR_EQUAL -> compileComparison(call)
      SqlKind.IS_NULL, SqlKind.IS_NOT_NULL -> compileNullCheck(call)
      SqlKind.SEARCH -> compileSearch(call)
      SqlKind.OTHER_FUNCTION -> compileHasClass(call)
      else -> null
    }
  }

  private fun combine(nodes: List<RexNode>, all: Boolean): ElementPredicate? {
    val predicates = mutableListOf<ElementPredicate>()
    for (node in nodes) {
      predicates.add(compilePredicate(node) ?: return null)
    }
    return if (all) {
      { pos, element -> predicates.all { it(pos, element) } }
    } else {
      { pos, element -> predicates.any { it(pos, element) } }
    }
  }

  private fun compileComparison(call: RexCall): ElementPredicate? {
    if (call.operands.size != 2) {
      return null
    }
    val left = call.operands[0]
    val right = call.operands[1]
    val input: RexInputRef
    val literal: RexLiteral
    val inputOnLeft: Boolean
    when {
      left is RexInputRef && right is RexLiteral -> {
        input = left
        literal = right
        inputOnLeft = true
      }
      left is RexLiteral && right is RexInputRef -> {
        input = right
        literal = left
        inputOnLeft = false
      }
      else -> return null
    }
    if (input.index !in COLUMNS.indices || literal.isNull) {
      return null
    }

    val kind = if (inputOnLeft) call.kind else reverse(call.kind)
    val expected = literalValue(input.index, literal) ?: return null
    if (input.index != 0 && kind !in setOf(SqlKind.EQUALS, SqlKind.NOT_EQUALS)) {
      return null
    }
    return { pos, element ->
      val actual = columnValue(input.index, pos, element)
      actual != null && compare(actual, expected, kind)
    }
  }

  private fun compileNullCheck(call: RexCall): ElementPredicate? {
    val input = call.operands.singleOrNull() as? RexInputRef ?: return null
    if (input.index !in COLUMNS.indices) {
      return null
    }
    return if (call.kind == SqlKind.IS_NULL) {
      { pos, element -> columnValue(input.index, pos, element) == null }
    } else {
      { pos, element -> columnValue(input.index, pos, element) != null }
    }
  }

  private fun compileSearch(call: RexCall): ElementPredicate? {
    if (call.operands.size != 2) {
      return null
    }
    val input = call.operands[0] as? RexInputRef ?: return null
    val literal = call.operands[1] as? RexLiteral ?: return null
    val sarg = literal.value as? Sarg<*> ?: return null
    if (input.index !in COLUMNS.indices || !sarg.isPoints) {
      return null
    }
    val points = mutableSetOf<Any>()
    for (range in sarg.rangeSet.asRanges()) {
      val point = searchPoint(input.index, range.lowerEndpoint()) ?: return null
      points.add(point)
    }
    val matchesNull = sarg.nullAs == RexUnknownAs.TRUE
    return { pos, element ->
      val actual = columnValue(input.index, pos, element)
      if (actual == null) matchesNull else actual in points
    }
  }

  private fun compileHasClass(call: RexCall): ElementPredicate? {
    if (!call.operator.name.equals("HAS_CLASS", ignoreCase = true)
      || call.operands.size != 2) {
      return null
    }
    val input = call.operands[0] as? RexInputRef ?: return null
    val literal = call.operands[1] as? RexLiteral ?: return null
    if (input.index != 3 || literal.isNull) {
      return null
    }
    val className = runCatching { RexLiteral.stringValue(literal) }.getOrNull() ?: return null
    return { pos, element ->
      PageFunctions.hasClass(columnValue(input.index, pos, element) as String?, className)
    }
  }

  private fun literalValue(column: Int, literal: RexLiteral): Any? =
    if (column == 0) {
      runCatching { RexLiteral.bigDecimalValue(literal).intValueExact() }.getOrNull()
    } else {
      runCatching { RexLiteral.stringValue(literal) }.getOrNull()
    }

  private fun searchPoint(column: Int, point: Any): Any? =
    if (column == 0) {
      exactInt(point)
    } else {
      when (point) {
        is NlsString -> point.value
        is String -> point
        else -> null
      }
    }

  private fun compare(actual: Any, expected: Any, kind: SqlKind): Boolean =
    when (kind) {
      SqlKind.EQUALS -> actual == expected
      SqlKind.NOT_EQUALS -> actual != expected
      SqlKind.LESS_THAN -> actual is Int && expected is Int && actual < expected
      SqlKind.LESS_THAN_OR_EQUAL -> actual is Int && expected is Int && actual <= expected
      SqlKind.GREATER_THAN -> actual is Int && expected is Int && actual > expected
      SqlKind.GREATER_THAN_OR_EQUAL -> actual is Int && expected is Int && actual >= expected
      else -> false
    }

  private fun reverse(kind: SqlKind): SqlKind =
    when (kind) {
      SqlKind.LESS_THAN -> SqlKind.GREATER_THAN
      SqlKind.LESS_THAN_OR_EQUAL -> SqlKind.GREATER_THAN_OR_EQUAL
      SqlKind.GREATER_THAN -> SqlKind.LESS_THAN
      SqlKind.GREATER_THAN_OR_EQUAL -> SqlKind.LESS_THAN_OR_EQUAL
      else -> kind
    }

  private fun exactInt(value: Any): Int? =
    try {
      when (value) {
        is BigDecimal -> value.intValueExact()
        is BigInteger -> value.intValueExact()
        is Byte, is Short, is Int -> (value as Number).toInt()
        is Long -> Math.toIntExact(value)
        else -> null
      }
    } catch (_: ArithmeticException) {
      null
    }

  private fun attrOrNull(el: Element, attr: String): String? =
    if (el.hasAttr(attr)) el.attr(attr) else null

  /** Attribute value resolved to an absolute URL when possible. */
  private fun linkOrNull(el: Element, attr: String): String? {
    if (!el.hasAttr(attr)) {
      return null
    }
    return el.absUrl(attr).ifEmpty { el.attr(attr) }
  }
}
