package io.querycat

import io.querycat.fetch.HttpFetcher
import io.querycat.fetch.ObscuraFetcher

import org.apache.calcite.DataContext
import org.apache.calcite.linq4j.Enumerable
import org.apache.calcite.linq4j.Linq4j
import org.apache.calcite.rel.type.RelDataType
import org.apache.calcite.rel.type.RelDataTypeFactory
import org.apache.calcite.schema.ScannableTable
import org.apache.calcite.schema.impl.AbstractTable
import org.apache.calcite.sql.type.SqlTypeName
import org.jsoup.nodes.Element

/**
 * A web page exposed as a table: one row per HTML element, in document order.
 *
 * Columns: pos (1-based document-order index, INTEGER), then tag, id, class,
 * name, text, href, src, html — VARCHAR, absent attributes are NULL.
 */
class PageTable(
  private val url: String,
  private val options: FetchOptions,
) : AbstractTable(), ScannableTable {

  companion object {
    val COLUMNS = arrayOf("pos", "tag", "id", "class", "name", "text", "href", "src", "html")
  }

  @Volatile private var rows: List<Array<Any?>>? = null

  override fun getRowType(typeFactory: RelDataTypeFactory): RelDataType {
    val varchar = typeFactory.createTypeWithNullability(
      typeFactory.createSqlType(SqlTypeName.VARCHAR), true)
    val builder = typeFactory.builder()
    builder.add("pos", typeFactory.createSqlType(SqlTypeName.INTEGER))
    COLUMNS.filter { it != "pos" }.forEach { builder.add(it, varchar) }
    return builder.build()
  }

  override fun scan(root: DataContext): Enumerable<Array<Any?>> =
    Linq4j.asEnumerable(load())

  @Synchronized
  private fun load(): List<Array<Any?>> {
    rows?.let { return it }
    val doc = try {
      val fetcher = if (options.render == "browser") ObscuraFetcher() else HttpFetcher()
      fetcher.fetch(url, options)
    } catch (e: Exception) {
      throw RuntimeException("Failed to fetch $url: ${e.message}", e)
    }
    val result = doc.allElements.mapIndexed { index, el ->
      arrayOf<Any?>(
        index + 1,
        el.tagName(),
        attrOrNull(el, "id"),
        attrOrNull(el, "class"),
        attrOrNull(el, "name"),
        el.text().ifEmpty { null },
        linkOrNull(el, "href"),
        linkOrNull(el, "src"),
        el.outerHtml(),
      )
    }
    rows = result
    return result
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
