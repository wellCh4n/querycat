package io.querycat.fetch

import io.querycat.FetchOptions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class HttpFetcherTest {

  @Test fun appliesRequestControlsToJsoupConnection() {
    val options = FetchOptions()
    options.set("useragent", "querycat-test/1.0")
    options.set("headers", """{"Accept-Language":"zh-CN","X-Test":"yes"}""")
    options.set("cookies", """{"session":"abc"}""")
    options.set("max_body_size", "12345")
    options.set("follow_redirects", "false")

    val request = HttpFetcher()
      .connection("https://example.test/page", options)
      .request()

    assertEquals("querycat-test/1.0", request.header("User-Agent"))
    assertEquals("zh-CN", request.header("Accept-Language"))
    assertEquals("yes", request.header("X-Test"))
    assertEquals("abc", request.cookie("session"))
    assertEquals(12_345, request.maxBodySize())
    assertFalse(request.followRedirects())
  }
}
