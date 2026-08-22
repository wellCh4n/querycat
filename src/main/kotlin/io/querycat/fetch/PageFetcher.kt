package io.querycat.fetch

import io.querycat.FetchOptions
import org.jsoup.nodes.Document

/**
 * Strategy for turning a URL into a parsed DOM. Two implementations:
 * [HttpFetcher] (plain HTTP, server-rendered pages) and [ObscuraFetcher]
 * (headless browser, client-side-rendered pages).
 */
interface PageFetcher {
  fun fetch(url: String, options: FetchOptions): Document
}
