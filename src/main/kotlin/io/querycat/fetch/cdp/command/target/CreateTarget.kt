package io.querycat.fetch.cdp.command.target

import io.querycat.fetch.cdp.CdpCommand
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode

/** Opens a new page target; returns the target id. */
data class CreateTarget(val url: String) : CdpCommand<String> {

  override fun method(): String = "Target.createTarget"

  override fun writeParams(params: ObjectNode) {
    params.put("url", url)
  }

  override fun parse(result: JsonNode): String = result.get("targetId").asText()
}
