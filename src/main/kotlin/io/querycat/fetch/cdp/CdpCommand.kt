package io.querycat.fetch.cdp

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode

/**
 * A typed Chrome DevTools Protocol command: knows its method name, how to
 * serialize its parameters, and how to parse the result payload into [R].
 * Implementations live under `cdp/command/<domain>/`, one class per command;
 * the transport ([CdpClient]) stays protocol-agnostic.
 */
interface CdpCommand<R> {

  /** Fully qualified CDP method, e.g. `"Page.navigate"`. */
  fun method(): String

  /** Writes this command's parameters; default is no parameters. */
  fun writeParams(params: ObjectNode) {}

  /** Parses the CDP `result` object into the command's return type. */
  fun parse(result: JsonNode): R
}
