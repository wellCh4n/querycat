package io.querycat.fetch

import io.querycat.FetchOptions
import org.jsoup.Connection
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.File
import java.net.URI

/** Fetches raw HTML over HTTP with jsoup; no JavaScript is executed. */
class HttpFetcher : PageFetcher {

  override fun fetch(url: String, options: FetchOptions): Document {
    if (url.startsWith("file:")) {
      return Jsoup.parse(File(URI.create(url)), null)
    }
    return connection(url, options).get()
  }

  internal fun connection(url: String, options: FetchOptions): Connection {
    val connection = Jsoup.connect(url)
      .userAgent(options.userAgent)
      .timeout(options.timeoutMillis)
      .followRedirects(options.followRedirects)
      .headers(options.headers)
      .cookies(options.cookies)
    options.maxBodySizeBytes?.let { connection.maxBodySize(it) }
    options.proxyHost?.let { connection.proxy(it, options.proxyPort) }
    return connection
  }
}
