package io.querycat.fetch.cdp.command.target

import io.querycat.fetch.cdp.CdpCommand
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode

/** Attaches to a target with a flattened session; returns the session id. */
data class AttachToTarget(val targetId: String) : CdpCommand<String> {

  override fun method(): String = "Target.attachToTarget"

  override fun writeParams(params: ObjectNode) {
    params.put("targetId", targetId).put("flatten", true)
  }

  override fun parse(result: JsonNode): String = result.get("sessionId").asText()
}
