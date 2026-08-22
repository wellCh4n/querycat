package io.querycat

import com.fasterxml.jackson.databind.ObjectMapper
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
 * SET cache_ttl = 300;            -- seconds; 0 disables reuse
 * SET headers = '{"Accept-Language":"zh-CN"}';
 * SET cookies = '{"session":"abc"}';
 * SET max_body_size = 10485760;   -- bytes; 0 means unlimited
 * SET follow_redirects = true;
 * SET wait_for = '.product-list'; -- browser mode CSS selector
 * SET wait_timeout = 10000;       -- milliseconds
 * ```
 *
 * Initial values come from the `querycat.proxy`, `querycat.userAgent`,
 * `querycat.timeout`, `querycat.render`, `querycat.threads`,
 * `querycat.cacheTtl`, `querycat.headers`, `querycat.cookies`,
 * `querycat.maxBodySize`, `querycat.followRedirects`, `querycat.waitFor`, and
 * `querycat.waitTimeout` system properties when present.
 * Standard JVM proxy properties (`https.proxyHost` etc.) are also honored by
 * the underlying HTTP client without any querycat configuration.
 */
class FetchOptions {

  companion object {
    private val MAPPER = ObjectMapper()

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

  /** Null means cache for the connection lifetime; zero disables cross-query reuse. */
  @Volatile var cacheTtlSeconds: Long? = null
    private set

  /** Additional HTTP-mode request headers. */
  @Volatile var headers: Map<String, String> = emptyMap()
    private set

  /** Additional HTTP-mode request cookies. */
  @Volatile var cookies: Map<String, String> = emptyMap()
    private set

  /** Null preserves jsoup's default; zero allows an unlimited response body. */
  @Volatile var maxBodySizeBytes: Int? = null
    private set

  /** Redirect policy for HTTP mode. Browser navigation always follows redirects. */
  @Volatile var followRedirects: Boolean = true
    private set

  /** CSS selector that browser mode waits for after the load event. */
  @Volatile var waitFor: String? = null
    private set

  /** Null uses [timeoutMillis] as the browser selector wait timeout. */
  @Volatile var waitTimeoutMillis: Int? = null
    private set

  init {
    System.getProperty("querycat.userAgent")?.let { userAgent = it }
    System.getProperty("querycat.timeout")?.let { timeoutMillis = it.trim().toInt() }
    System.getProperty("querycat.proxy")?.let { setProxy(it) }
    System.getProperty("querycat.render")?.let { set("render", it) }
    System.getProperty("querycat.threads")?.let { set("threads", it) }
    System.getProperty("querycat.cacheTtl")?.let { set("cache_ttl", it) }
    System.getProperty("querycat.headers")?.let { set("headers", it) }
    System.getProperty("querycat.cookies")?.let { set("cookies", it) }
    System.getProperty("querycat.maxBodySize")?.let { set("max_body_size", it) }
    System.getProperty("querycat.followRedirects")?.let { set("follow_redirects", it) }
    System.getProperty("querycat.waitFor")?.let { set("wait_for", it) }
    System.getProperty("querycat.waitTimeout")?.let { set("wait_timeout", it) }
  }

  /**
   * Applies a `SET key = value` assignment. Recognized keys
   * (case-insensitive): `proxy`, `useragent` / `user_agent`, `timeout`,
   * `render`, `threads`, `cache_ttl`, `headers`, `cookies`, `max_body_size`,
   * `follow_redirects`, `wait_for`, and `wait_timeout`. A null/empty value
   * resets the key to its default.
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
      "cachettl", "cache_ttl" -> {
        val seconds = if (empty) null else value!!.trim().toLong()
        require(seconds == null || seconds >= 0) {
          "cache_ttl must be zero or greater, got: $value"
        }
        cacheTtlSeconds = seconds
      }
      "headers" -> headers = if (empty) emptyMap() else parseStringMap("headers", value!!)
      "cookies" -> cookies = if (empty) emptyMap() else parseStringMap("cookies", value!!)
      "maxbodysize", "max_body_size" -> {
        val bytes = if (empty) null else value!!.trim().toInt()
        require(bytes == null || bytes >= 0) {
          "max_body_size must be zero or greater, got: $value"
        }
        maxBodySizeBytes = bytes
      }
      "followredirects", "follow_redirects" ->
        followRedirects = if (empty) true else parseBoolean("follow_redirects", value!!)
      "waitfor", "wait_for" -> waitFor = if (empty) null else value
      "waittimeout", "wait_timeout" -> {
        val millis = if (empty) null else value!!.trim().toInt()
        require(millis == null || millis > 0) {
          "wait_timeout must be greater than zero, got: $value"
        }
        waitTimeoutMillis = millis
      }
      else -> throw IllegalArgumentException(
        "Unknown variable '$key'; supported: proxy, useragent, timeout, render, threads, " +
          "cache_ttl, headers, cookies, max_body_size, follow_redirects, wait_for, wait_timeout")
    }
  }

  private fun parseStringMap(key: String, value: String): Map<String, String> {
    val objectNode = try {
      MAPPER.readTree(value)
    } catch (e: Exception) {
      throw IllegalArgumentException("$key must be a JSON object of string values", e)
    }
    require(objectNode.isObject) { "$key must be a JSON object of string values" }
    val result = linkedMapOf<String, String>()
    for ((name, node) in objectNode.properties()) {
      require(name.isNotBlank() && node.isTextual) {
        "$key must be a JSON object with non-empty names and string values"
      }
      result[name] = node.asText()
    }
    return result.toMap()
  }

  private fun parseBoolean(key: String, value: String): Boolean =
    when (value.trim().lowercase(Locale.ROOT)) {
      "true" -> true
      "false" -> false
      else -> throw IllegalArgumentException("$key must be true or false, got: $value")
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
