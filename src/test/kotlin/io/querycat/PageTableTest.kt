package io.querycat

import org.apache.calcite.DataContexts
import org.apache.calcite.jdbc.JavaTypeFactoryImpl
import org.apache.calcite.rex.RexBuilder
import org.apache.calcite.rex.RexNode
import org.apache.calcite.sql.`fun`.SqlStdOperatorTable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class PageTableTest {

  companion object {
    @BeforeAll @JvmStatic fun initializeDriver() {
      Class.forName("io.querycat.jdbc.QueryCatDriver")
    }
  }

  @Test fun pushesEqualityAndProjectionIntoScan() {
    val table = table("<html><body><p id=target>yes</p><p id=other>no</p></body></html>")
    val typeFactory = JavaTypeFactoryImpl()
    val rowType = table.getRowType(typeFactory)
    val rex = RexBuilder(typeFactory)
    val id = rex.makeInputRef(rowType.fieldList[2].type, 2)
    val filters = mutableListOf<RexNode>(
      rex.makeCall(SqlStdOperatorTable.EQUALS, id, rex.makeLiteral("target")))

    val rows = table.scan(DataContexts.EMPTY, filters, intArrayOf(1)).toList()

    assertEquals(0, filters.size)
    assertEquals(1, rows.size)
    assertEquals(1, rows.single().size)
    assertEquals("p", rows.single()[0])
  }

  @Test fun leavesUnsupportedPredicatesForCalcite() {
    val table = table("<html><body><p>text</p></body></html>")
    val typeFactory = JavaTypeFactoryImpl()
    val rowType = table.getRowType(typeFactory)
    val rex = RexBuilder(typeFactory)
    val tag = rex.makeInputRef(rowType.fieldList[1].type, 1)
    val filters = mutableListOf<RexNode>(
      rex.makeCall(SqlStdOperatorTable.LIKE, tag, rex.makeLiteral("p%")))

    table.scan(DataContexts.EMPTY, filters, intArrayOf(1)).toList()

    assertEquals(1, filters.size)
  }

  @Test fun pushesPointSearchIntoScan() {
    val table = table("<html><body><p id=first>one</p><p id=second>two</p></body></html>")
    val typeFactory = JavaTypeFactoryImpl()
    val rowType = table.getRowType(typeFactory)
    val rex = RexBuilder(typeFactory)
    val id = rex.makeInputRef(rowType.fieldList[2].type, 2)
    val filters = mutableListOf(
      rex.makeIn(id, listOf(rex.makeLiteral("first"), rex.makeLiteral("second"))))

    val rows = table.scan(DataContexts.EMPTY, filters, intArrayOf(2)).toList()

    assertEquals(0, filters.size)
    assertEquals(setOf("first", "second"), rows.map { it[0] }.toSet())
  }

  @Test fun pushesCombinedPositionAndNullChecks() {
    val table = table("<html><body><p id=first>one</p><p>two</p></body></html>")
    val typeFactory = JavaTypeFactoryImpl()
    val rowType = table.getRowType(typeFactory)
    val rex = RexBuilder(typeFactory)
    val pos = rex.makeInputRef(rowType.fieldList[0].type, 0)
    val id = rex.makeInputRef(rowType.fieldList[2].type, 2)
    val positivePos = rex.makeCall(
      SqlStdOperatorTable.LESS_THAN, rex.makeExactLiteral(BigDecimal.ZERO), pos)
    val idPresent = rex.makeCall(SqlStdOperatorTable.IS_NOT_NULL, id)
    val filters = mutableListOf<RexNode>(
      rex.makeCall(SqlStdOperatorTable.AND, positivePos, idPresent))

    val rows = table.scan(DataContexts.EMPTY, filters, intArrayOf(2)).toList()

    assertEquals(0, filters.size)
    assertEquals(listOf("first"), rows.map { it[0] })
  }

  private fun table(html: String): PageTable {
    val file = Files.createTempFile("querycat-page-table", ".html")
    file.toFile().deleteOnExit()
    Files.writeString(file, html, StandardCharsets.UTF_8)
    return PageTable(file.toUri().toString(), FetchOptions())
  }
}
