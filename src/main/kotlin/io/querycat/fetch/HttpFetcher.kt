package io.querycat.fetch

import io.querycat.FetchOptions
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
    val connection = Jsoup.connect(url)
      .userAgent(options.userAgent)
      .timeout(options.timeoutMillis)
      .followRedirects(true)
    options.proxyHost?.let { connection.proxy(it, options.proxyPort) }
    return connection.get()
  }
}
