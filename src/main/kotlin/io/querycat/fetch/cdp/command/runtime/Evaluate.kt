package io.querycat.fetch.cdp.command.runtime

import io.querycat.fetch.cdp.CdpCommand
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode

/** Evaluates a JavaScript expression and returns its value as text. */
data class Evaluate(val expression: String) : CdpCommand<String> {

  override fun method(): String = "Runtime.evaluate"

  override fun writeParams(params: ObjectNode) {
    params.put("expression", expression).put("returnByValue", true)
  }

  override fun parse(result: JsonNode): String {
    if (result.has("exceptionDetails")) {
      val details = result.path("exceptionDetails")
      val description = details.path("exception").path("description").asText()
        .ifEmpty { details.path("text").asText("JavaScript evaluation failed") }
      throw IllegalArgumentException(description)
    }
    return result.path("result").path("value").asText()
  }
}
