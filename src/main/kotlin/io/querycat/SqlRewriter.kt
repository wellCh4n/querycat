package io.querycat

import org.apache.calcite.avatica.util.Casing
import org.apache.calcite.avatica.util.Quoting
import org.apache.calcite.sql.SqlCall
import org.apache.calcite.sql.SqlCharStringLiteral
import org.apache.calcite.sql.SqlDialect
import org.apache.calcite.sql.SqlFunctionCategory
import org.apache.calcite.sql.SqlIdentifier
import org.apache.calcite.sql.SqlKind
import org.apache.calcite.sql.SqlNode
import org.apache.calcite.sql.SqlNodeList
import org.apache.calcite.sql.SqlUnresolvedFunction
import org.apache.calcite.sql.`fun`.SqlStdOperatorTable
import org.apache.calcite.sql.parser.SqlParser
import org.apache.calcite.sql.parser.SqlParserPos
import org.apache.calcite.sql.util.SqlShuttle
import org.apache.calcite.sql.validate.SqlConformanceEnum

/**
 * Rewrites user SQL before execution: predicates on the `class` column get
 * CSS semantics — `class = 'a'` → `HAS_CLASS(class, 'a')`,
 * `class IN ('a','b')` → `HAS_CLASS(class,'a') OR HAS_CLASS(class,'b')`, and
 * the negated forms accordingly. This works at any nesting depth
 * (AND/OR/NOT/parentheses), because it is an AST rewrite, not a text
 * substitution.
 *
 * Table names (URLs) must be backtick-quoted identifiers, which is what the
 * connection's parser (lex=JAVA) accepts natively.
 */
object SqlRewriter {

  private val HAS_CLASS = SqlUnresolvedFunction(
    SqlIdentifier("HAS_CLASS", SqlParserPos.ZERO),
    null, null, null, null,
    SqlFunctionCategory.USER_DEFINED_FUNCTION)

  /** Unparse dialect matching the connection's lex=JAVA parser. Charset
   * prefixes are suppressed so non-Latin literals round-trip verbatim. */
  private val DIALECT = object : SqlDialect(
    EMPTY_CONTEXT.withIdentifierQuoteString("`")) {
    override fun supportsCharSet(): Boolean = false
  }

  /**
   * Rewrites a statement. Never throws on unparsable input: if the query
   * cannot be parsed, the input is returned as-is and the engine reports the
   * real error.
   */
  fun rewrite(sql: String): String {
    val s = sql.trim().trimEnd(';').trim()
    return try {
      val node = SqlParser.create(s, parserConfig()).parseQuery()
      node.accept(ClassPredicateShuttle())!!.toSqlString(DIALECT).sql
    } catch (e: Exception) {
      s
    }
  }

  private fun parserConfig(): SqlParser.Config =
    SqlParser.config()
      .withQuoting(Quoting.BACK_TICK)
      .withQuotedCasing(Casing.UNCHANGED)
      .withUnquotedCasing(Casing.UNCHANGED)
      .withCaseSensitive(true)
      .withConformance(SqlConformanceEnum.LENIENT)

  /** Rewrites equality and IN predicates on the `class` column. */
  private class ClassPredicateShuttle : SqlShuttle() {

    override fun visit(call: SqlCall): SqlNode? {
      when (call.kind) {
        SqlKind.EQUALS, SqlKind.NOT_EQUALS -> {
          val left: SqlNode = call.operand(0)
          val right: SqlNode = call.operand(1)
          val column = when {
            isClassColumn(left) -> left
            isClassColumn(right) -> right
            else -> null
          }
          val literal = if (column === left) right else left
          if (column != null && literal is SqlCharStringLiteral) {
            val has = hasClassCall(column, literal, call.parserPosition)
            return if (call.kind == SqlKind.EQUALS) has else not(has)
          }
        }
        SqlKind.IN, SqlKind.NOT_IN -> {
          val column: SqlNode = call.operand(0)
          val values = call.operand<SqlNode>(1)
          if (isClassColumn(column) && values is SqlNodeList
            && values.isNotEmpty() && values.all { it is SqlCharStringLiteral }) {
            val pos = call.parserPosition
            val any = values
              .map { hasClassCall(column, it, pos) }
              .reduce { acc, node -> SqlStdOperatorTable.OR.createCall(pos, acc, node) }
            return if (call.kind == SqlKind.IN) any else not(any)
          }
        }
        else -> {}
      }
      return super.visit(call)
    }

    private fun isClassColumn(node: SqlNode): Boolean =
      node is SqlIdentifier && node.names.isNotEmpty()
        && node.names.last().equals("class", ignoreCase = true)

    private fun hasClassCall(column: SqlNode, literal: SqlNode, pos: SqlParserPos): SqlNode =
      HAS_CLASS.createCall(pos, column, literal)

    private fun not(node: SqlNode): SqlNode =
      SqlStdOperatorTable.NOT.createCall(node.parserPosition, node)
  }
}
