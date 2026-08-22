package io.querycat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SqlRewriterTest {

  /** Rewrites and strips identifier quoting, for predicate-shape assertions. */
  private fun bare(sql: String): String = SqlRewriter.rewrite(sql).replace("`", "")

  @Test fun keepsBacktickFrom() {
    val out = SqlRewriter.rewrite("SELECT * FROM `https://example.com`")
    assertTrue(out.contains("`https://example.com`"), out)
  }

  @Test fun classEqualsBecomesHasClass() {
    val out = bare("SELECT * FROM `https://e.com` WHERE class = 'aaa' OR id = 'bbb'")
    assertTrue(out.contains("HAS_CLASS(class, 'aaa')"), out)
    assertTrue(out.contains("id = 'bbb'"), out)
  }

  @Test fun reversedClassEqualsBecomesHasClass() {
    val out = bare("SELECT * FROM `https://e.com` WHERE 'aaa' = class")
    assertTrue(out.contains("HAS_CLASS(class, 'aaa')"), out)
  }

  @Test fun classNotEqualsBecomesNotHasClass() {
    val out = bare("SELECT * FROM `https://e.com` WHERE class <> 'aaa'")
    assertTrue(out.contains("NOT HAS_CLASS(class, 'aaa')")
      || out.contains("NOT (HAS_CLASS(class, 'aaa'))"), out)
  }

  @Test fun classInBecomesHasClassDisjunction() {
    val out = bare("SELECT * FROM `https://e.com` WHERE class IN ('a', 'b')")
    assertTrue(out.contains("HAS_CLASS(class, 'a')"), out)
    assertTrue(out.contains("HAS_CLASS(class, 'b')"), out)
    assertTrue(out.contains("OR"), out)
    assertFalse(out.contains(" IN "), out)
  }

  @Test fun classNotInBecomesNegatedDisjunction() {
    val out = bare("SELECT * FROM `https://e.com` WHERE class NOT IN ('a', 'b')")
    assertTrue(out.contains("NOT"), out)
    assertTrue(out.contains("HAS_CLASS(class, 'a')"), out)
  }

  @Test fun idInIsLeftAlone() {
    val out = bare("SELECT * FROM `https://e.com` WHERE id IN ('a', 'b')")
    assertTrue(out.contains("id IN ('a', 'b')"), out)
  }

  @Test fun classLikeIsLeftAlone() {
    val out = bare("SELECT * FROM `https://e.com` WHERE class LIKE '%nav%'")
    assertTrue(out.contains("LIKE"), out)
    assertFalse(out.contains("HAS_CLASS"), out)
  }

  @Test fun trailingSemicolonIsStripped() {
    val out = SqlRewriter.rewrite("SELECT * FROM `https://e.com`;")
    assertFalse(out.contains(";"), out)
  }

  @Test fun hasClassFunctionSemantics() {
    assertTrue(PageFunctions.hasClass("aaa bbb", "aaa"))
    assertTrue(PageFunctions.hasClass("  aaa   bbb ", "bbb"))
    assertFalse(PageFunctions.hasClass("aaa bbb", "aa"))
    assertFalse(PageFunctions.hasClass(null, "aaa"))
    assertFalse(PageFunctions.hasClass("aaa", null))
  }

  @Test fun unparsableSqlIsReturnedAsIs() {
    val out = SqlRewriter.rewrite("SELEKT * FROM `https://e.com`")
    assertEquals("SELEKT * FROM `https://e.com`", out)
  }
}
