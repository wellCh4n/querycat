package io.querycat.fetch.cdp.command.page

import io.querycat.fetch.cdp.CdpCommand
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode

/** Navigates the page to a URL. */
data class Navigate(val url: String) : CdpCommand<Unit> {

  override fun method(): String = "Page.navigate"

  override fun writeParams(params: ObjectNode) {
    params.put("url", url)
  }

  override fun parse(result: JsonNode) {}
}
