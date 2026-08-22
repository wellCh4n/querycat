package io.querycat.fetch.cdp.command.page

import io.querycat.fetch.cdp.CdpCommand
import com.fasterxml.jackson.databind.JsonNode

/** Enables Page-domain events (required before waiting for load events). */
class EnablePage : CdpCommand<Unit> {

  override fun method(): String = "Page.enable"

  override fun parse(result: JsonNode) {}
}
