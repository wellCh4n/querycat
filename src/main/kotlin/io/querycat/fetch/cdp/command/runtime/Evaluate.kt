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

  override fun parse(result: JsonNode): String =
    result.path("result").path("value").asText()
}
