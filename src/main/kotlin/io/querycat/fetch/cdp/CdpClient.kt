package io.querycat.fetch.cdp

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper

import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Minimal Chrome DevTools Protocol client over the JDK's built-in WebSocket.
 * Transport only: message framing, id/response pairing, event waiting. What
 * to say is expressed as typed [CdpCommand]s passed to [send]; no external
 * runtime, no generated bindings.
 */
class CdpClient private constructor(private val webSocket: WebSocket) {

  companion object {
    private val MAPPER = ObjectMapper()

    fun connect(wsUrl: String): CdpClient {
      val listener = Listener()
      val ws = HttpClient.newHttpClient().newWebSocketBuilder()
        .buildAsync(URI.create(wsUrl), listener).join()
      return CdpClient(ws).also { listener.client = it }
    }
  }

  private val nextId = AtomicLong(1)
  private val pending = ConcurrentHashMap<Long, CompletableFuture<JsonNode>>()
  private val eventWaiters = CopyOnWriteArrayList<EventWaiter>()

  private data class EventWaiter(
    val method: String,
    val sessionId: String?,
    val future: CompletableFuture<JsonNode>,
  )

  fun close() {
    webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "bye")
  }

  /** Sends a typed command and returns its parsed result. */
  fun <R> send(command: CdpCommand<R>, sessionId: String?, timeoutMillis: Long): R {
    val params = MAPPER.createObjectNode()
    command.writeParams(params)
    return command.parse(call(command.method(), params, sessionId, timeoutMillis))
  }

  /** Raw command dispatch; waits for the response, throws on protocol errors. */
  private fun call(
    method: String,
    params: JsonNode,
    sessionId: String?,
    timeoutMillis: Long,
  ): JsonNode {
    val id = nextId.getAndIncrement()
    val message = MAPPER.createObjectNode()
    message.put("id", id)
    message.put("method", method)
    message.set<JsonNode>("params", params)
    sessionId?.let { message.put("sessionId", it) }
    val future = CompletableFuture<JsonNode>()
    pending[id] = future
    webSocket.sendText(MAPPER.writeValueAsString(message), true).join()
    try {
      val response = future.get(timeoutMillis, TimeUnit.MILLISECONDS)
      check(!response.has("error")) {
        "$method failed: ${response.get("error").path("message").asText()}"
      }
      return response.path("result")
    } finally {
      pending.remove(id)
    }
  }

  /** Registers interest in the next matching event; complete before sending
   * the command that triggers it to avoid races. */
  fun expectEvent(method: String, sessionId: String?): CompletableFuture<JsonNode> {
    val future = CompletableFuture<JsonNode>()
    eventWaiters.add(EventWaiter(method, sessionId, future))
    return future
  }

  private fun dispatch(message: JsonNode) {
    if (message.has("id")) {
      pending[message.get("id").asLong()]?.complete(message)
      return
    }
    val method = message.path("method").asText()
    val sessionId = if (message.hasNonNull("sessionId")) {
      message.get("sessionId").asText()
    } else {
      null
    }
    for (waiter in eventWaiters) {
      if (waiter.method == method
        && (waiter.sessionId == null || waiter.sessionId == sessionId)) {
        eventWaiters.remove(waiter)
        waiter.future.complete(message.path("params"))
      }
    }
  }

  /** Reassembles fragmented text frames and dispatches complete messages. */
  private class Listener : WebSocket.Listener {
    @Volatile var client: CdpClient? = null
    private val buffer = StringBuilder()

    override fun onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
      buffer.append(data)
      if (last) {
        val text = buffer.toString()
        buffer.setLength(0)
        try {
          client?.dispatch(MAPPER.readTree(text))
        } catch (ignored: Exception) {
          // malformed frame: nothing sensible to do, keep the connection up
        }
      }
      ws.request(1)
      return null
    }

    override fun onError(ws: WebSocket, error: Throwable) {
      client?.let { c ->
        c.pending.values.forEach { it.completeExceptionally(error) }
        c.eventWaiters.forEach { it.future.completeExceptionally(error) }
      }
    }
  }
}
