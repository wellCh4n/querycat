package io.querycat.fetch.cdp.command.target

import io.querycat.fetch.cdp.CdpCommand
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode

/** Closes a target. */
data class CloseTarget(val targetId: String) : CdpCommand<Unit> {

  override fun method(): String = "Target.closeTarget"

  override fun writeParams(params: ObjectNode) {
    params.put("targetId", targetId)
  }

  override fun parse(result: JsonNode) {}
}
