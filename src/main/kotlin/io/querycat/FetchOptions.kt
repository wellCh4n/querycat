package io.querycat

import java.util.Locale

/**
 * Mutable per-connection page-fetching options, MySQL-style:
 *
 * ```sql
 * SET proxy = '127.0.0.1:7890';   -- HTTP proxy, '' or NULL to clear
 * SET useragent = 'curl/8.0';
 * SET timeout = 30000;            -- milliseconds
 * SET render = 'browser';         -- 'http' (default) or 'browser'
 * SET threads = 4;                -- maximum concurrent page fetches
 * ```
 *
 * Initial values come from the `querycat.proxy`, `querycat.userAgent`,
 * `querycat.timeout`, `querycat.render` and `querycat.threads` system
 * properties when present.
 * Standard JVM proxy properties (`https.proxyHost` etc.) are also honored by
 * the underlying HTTP client without any querycat configuration.
 */
class FetchOptions {

  companion object {
    const val DEFAULT_USER_AGENT: String =
      "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/127.0.0.0 Safari/537.36"
    const val DEFAULT_TIMEOUT_MILLIS: Int = 20_000
    const val DEFAULT_THREADS: Int = 1
  }

  @Volatile var userAgent: String = DEFAULT_USER_AGENT
    private set

  @Volatile var timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS
    private set

  /** Null when no proxy is configured. */
  @Volatile var proxyHost: String? = null
    private set

  @Volatile var proxyPort: Int = -1
    private set

  /** Rendering mode: `"http"` (plain fetch, no JavaScript) or `"browser"`
   * (Obscura headless browser, executes JavaScript). */
  @Volatile var render: String = "http"
    private set

  /** Maximum number of pages fetched concurrently within one query. */
  @Volatile var threads: Int = DEFAULT_THREADS
    private set

  init {
    System.getProperty("querycat.userAgent")?.let { userAgent = it }
    System.getProperty("querycat.timeout")?.let { timeoutMillis = it.trim().toInt() }
    System.getProperty("querycat.proxy")?.let { setProxy(it) }
    System.getProperty("querycat.render")?.let { set("render", it) }
    System.getProperty("querycat.threads")?.let { set("threads", it) }
  }

  /**
   * Applies a `SET key = value` assignment. Recognized keys
   * (case-insensitive): `proxy`, `useragent` / `user_agent`, `timeout`,
   * `render`, `threads`. A null/empty value resets the key to its default.
   *
   * @throws IllegalArgumentException on unknown keys or malformed values
   */
  fun set(key: String, value: String?) {
    val empty = value.isNullOrBlank() || value.equals("null", ignoreCase = true)
    when (key.lowercase(Locale.ROOT)) {
      "proxy" ->
        if (empty) {
          proxyHost = null
          proxyPort = -1
        } else {
          setProxy(value!!)
        }
      "useragent", "user_agent" ->
        userAgent = if (empty) DEFAULT_USER_AGENT else value!!
      "timeout" ->
        timeoutMillis = if (empty) DEFAULT_TIMEOUT_MILLIS else value!!.trim().toInt()
      "render" -> {
        val mode = if (empty) "http" else value!!.trim().lowercase(Locale.ROOT)
        require(mode == "http" || mode == "browser") {
          "render must be 'http' or 'browser', got: $value"
        }
        render = mode
      }
      "threads" -> {
        val count = if (empty) DEFAULT_THREADS else value!!.trim().toInt()
        require(count > 0) { "threads must be greater than zero, got: $value" }
        threads = count
      }
      else -> throw IllegalArgumentException(
        "Unknown variable '$key'; supported: proxy, useragent, timeout, render, threads")
    }
  }

  /** Accepts `host:port` or `http://host:port` (HTTP proxies only). */
  private fun setProxy(proxy: String) {
    var p = proxy.trim().replaceFirst(Regex("(?i)^https?://"), "").removeSuffix("/")
    val colon = p.lastIndexOf(':')
    require(colon > 0) { "proxy must be host:port, got: $proxy" }
    proxyHost = p.substring(0, colon)
    proxyPort = p.substring(colon + 1).toInt()
  }
}
