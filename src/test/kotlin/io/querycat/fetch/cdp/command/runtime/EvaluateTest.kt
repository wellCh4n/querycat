package io.querycat.fetch.cdp.command.runtime

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EvaluateTest {

  private val mapper = ObjectMapper()

  @Test fun returnsRemoteValueAsText() {
    val result = mapper.readTree("""{"result":{"type":"boolean","value":true}}""")

    assertEquals("true", Evaluate("true").parse(result))
  }

  @Test fun reportsJavaScriptExceptions() {
    val result = mapper.readTree(
      """{"exceptionDetails":{"text":"Uncaught","exception":{"description":"bad selector"}}}""")

    val error = assertThrows(IllegalArgumentException::class.java) {
      Evaluate("broken()").parse(result)
    }
    assertTrue(error.message!!.contains("bad selector"))
  }
}
