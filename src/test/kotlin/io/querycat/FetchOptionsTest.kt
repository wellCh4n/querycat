package io.querycat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class FetchOptionsTest {

  @Test fun defaults() {
    val o = FetchOptions()
    assertEquals(FetchOptions.DEFAULT_USER_AGENT, o.userAgent)
    assertEquals(FetchOptions.DEFAULT_TIMEOUT_MILLIS, o.timeoutMillis)
    assertEquals(FetchOptions.DEFAULT_THREADS, o.threads)
    assertNull(o.proxyHost)
  }

  @Test fun proxyHostPort() {
    val o = FetchOptions()
    o.set("proxy", "127.0.0.1:7890")
    assertEquals("127.0.0.1", o.proxyHost)
    assertEquals(7890, o.proxyPort)
  }

  @Test fun proxyWithScheme() {
    val o = FetchOptions()
    o.set("PROXY", "http://proxy.corp:8080/")
    assertEquals("proxy.corp", o.proxyHost)
    assertEquals(8080, o.proxyPort)
  }

  @Test fun proxyCleared() {
    val o = FetchOptions()
    o.set("proxy", "127.0.0.1:7890")
    o.set("proxy", "")
    assertNull(o.proxyHost)
  }

  @Test fun userAgentAndTimeout() {
    val o = FetchOptions()
    o.set("useragent", "curl/8.0")
    o.set("timeout", "30000")
    assertEquals("curl/8.0", o.userAgent)
    assertEquals(30000, o.timeoutMillis)
    o.set("user_agent", "NULL")
    assertEquals(FetchOptions.DEFAULT_USER_AGENT, o.userAgent)
  }

  @Test fun renderMode() {
    val o = FetchOptions()
    assertEquals("http", o.render)
    o.set("render", "BROWSER")
    assertEquals("browser", o.render)
    o.set("render", "")
    assertEquals("http", o.render)
    assertThrows(IllegalArgumentException::class.java) { o.set("render", "magic") }
  }

  @Test fun threadLimit() {
    val o = FetchOptions()
    o.set("threads", "4")
    assertEquals(4, o.threads)
    o.set("threads", "")
    assertEquals(FetchOptions.DEFAULT_THREADS, o.threads)
    assertThrows(IllegalArgumentException::class.java) { o.set("threads", "0") }
    assertThrows(IllegalArgumentException::class.java) { o.set("threads", "many") }
  }

  @Test fun unknownKeyRejected() {
    val o = FetchOptions()
    assertThrows(IllegalArgumentException::class.java) { o.set("nope", "x") }
  }

  @Test fun malformedProxyRejected() {
    val o = FetchOptions()
    assertThrows(IllegalArgumentException::class.java) { o.set("proxy", "noport") }
  }
}
