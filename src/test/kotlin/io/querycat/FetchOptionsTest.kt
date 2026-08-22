package io.querycat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FetchOptionsTest {

  @Test fun defaults() {
    val o = FetchOptions()
    assertEquals(FetchOptions.DEFAULT_USER_AGENT, o.userAgent)
    assertEquals(FetchOptions.DEFAULT_TIMEOUT_MILLIS, o.timeoutMillis)
    assertEquals(FetchOptions.DEFAULT_THREADS, o.threads)
    assertNull(o.cacheTtlSeconds)
    assertEquals(emptyMap<String, String>(), o.headers)
    assertEquals(emptyMap<String, String>(), o.cookies)
    assertNull(o.maxBodySizeBytes)
    assertTrue(o.followRedirects)
    assertNull(o.waitFor)
    assertNull(o.waitTimeoutMillis)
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

  @Test fun cacheTtl() {
    val o = FetchOptions()
    o.set("cache_ttl", "300")
    assertEquals(300, o.cacheTtlSeconds)
    o.set("cache_ttl", "0")
    assertEquals(0, o.cacheTtlSeconds)
    o.set("cache_ttl", "NULL")
    assertNull(o.cacheTtlSeconds)
    assertThrows(IllegalArgumentException::class.java) { o.set("cache_ttl", "-1") }
  }

  @Test fun httpRequestControls() {
    val o = FetchOptions()
    o.set("headers", """{"Accept-Language":"zh-CN","X-Test":"yes"}""")
    o.set("cookies", """{"session":"abc"}""")
    o.set("max_body_size", "10485760")
    o.set("follow_redirects", "false")

    assertEquals("zh-CN", o.headers["Accept-Language"])
    assertEquals("yes", o.headers["X-Test"])
    assertEquals(mapOf("session" to "abc"), o.cookies)
    assertEquals(10_485_760, o.maxBodySizeBytes)
    assertFalse(o.followRedirects)

    o.set("headers", "")
    o.set("cookies", "NULL")
    o.set("max_body_size", "NULL")
    o.set("follow_redirects", "")
    assertTrue(o.headers.isEmpty())
    assertTrue(o.cookies.isEmpty())
    assertNull(o.maxBodySizeBytes)
    assertTrue(o.followRedirects)
  }

  @Test fun malformedHttpRequestControlsAreRejected() {
    val o = FetchOptions()
    assertThrows(IllegalArgumentException::class.java) { o.set("headers", "[]") }
    assertThrows(IllegalArgumentException::class.java) { o.set("headers", """{"X":1}""") }
    assertThrows(IllegalArgumentException::class.java) { o.set("cookies", "not-json") }
    assertThrows(IllegalArgumentException::class.java) { o.set("max_body_size", "-1") }
    assertThrows(IllegalArgumentException::class.java) { o.set("follow_redirects", "yes") }
  }

  @Test fun browserWaitControls() {
    val o = FetchOptions()
    o.set("wait_for", ".product-list")
    o.set("wait_timeout", "10000")
    assertEquals(".product-list", o.waitFor)
    assertEquals(10_000, o.waitTimeoutMillis)

    o.set("wait_for", "NULL")
    o.set("wait_timeout", "")
    assertNull(o.waitFor)
    assertNull(o.waitTimeoutMillis)
    assertThrows(IllegalArgumentException::class.java) { o.set("wait_timeout", "0") }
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
