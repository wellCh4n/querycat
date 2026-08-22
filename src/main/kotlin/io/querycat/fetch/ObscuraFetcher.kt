package io.querycat.fetch

import io.querycat.FetchOptions
import io.querycat.fetch.cdp.CdpClient
import io.querycat.fetch.cdp.command.page.EnablePage
import io.querycat.fetch.cdp.command.page.Navigate
import io.querycat.fetch.cdp.command.runtime.Evaluate
import io.querycat.fetch.cdp.command.target.AttachToTarget
import io.querycat.fetch.cdp.command.target.CloseTarget
import io.querycat.fetch.cdp.command.target.CreateTarget

import com.fasterxml.jackson.databind.ObjectMapper

import org.jsoup.Jsoup
import org.jsoup.nodes.Document

import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.TimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.io.path.isExecutable
import kotlin.concurrent.withLock

/**
 * Renders pages in [Obscura](https://github.com/h4ckf0r0day/obscura),
 * a lightweight Rust headless browser with real V8 and a CDP server — a much
 * smaller alternative to Chromium (~50 MB single binary, ~30 MB RSS).
 *
 * The binary is resolved from, in order: the `querycat.obscura.path` system
 * property / `QUERYCAT_OBSCURA` environment variable, `obscura` on the PATH,
 * or an automatic one-time download of the release asset for this platform
 * into `~/.querycat/obscura/`. The `obscura serve` process is started lazily
 * on a free port and shared for the JVM's lifetime; querycat talks to it
 * directly over the Chrome DevTools Protocol: typed
 * [io.querycat.fetch.cdp.CdpCommand]s sent through a [CdpClient].
 */
class ObscuraFetcher : PageFetcher {

  companion object {
    private const val VERSION = "v0.2.0"
    private val MAPPER = ObjectMapper()

    private var client: CdpClient? = null
    private val clientLock = ReentrantLock()

    private fun client(): CdpClient = clientLock.withLock {
      client?.let { return it }
      val binary = resolveBinary()
      val port = freePort()
      val process = ProcessBuilder(binary, "serve", "--port", port.toString())
        .redirectErrorStream(true)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .start()
      waitForPort(port, process)
      val c = CdpClient.connect(webSocketUrl(port))
      client = c
      Runtime.getRuntime().addShutdownHook(Thread {
        try {
          c.close()
        } finally {
          process.destroy()
        }
      })
      c
    }

    /** The browser-level CDP endpoint, discovered via `/json/version`. */
    private fun webSocketUrl(port: Int): String {
      val response = HttpClient.newHttpClient().send(
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/json/version")).build(),
        HttpResponse.BodyHandlers.ofString())
      val wsUrl = MAPPER.readTree(response.body()).path("webSocketDebuggerUrl").asText()
      check(wsUrl.isNotEmpty()) {
        "No webSocketDebuggerUrl in /json/version response: ${response.body()}"
      }
      return wsUrl
    }

    private fun resolveBinary(): String {
      val explicit = System.getProperty("querycat.obscura.path",
        System.getenv("QUERYCAT_OBSCURA"))
      if (!explicit.isNullOrBlank()) {
        return explicit
      }
      val onPath = (System.getenv("PATH") ?: "")
        .split(java.io.File.pathSeparator)
        .map { Path.of(it, "obscura") }
        .firstOrNull { it.isExecutable() }
      return onPath?.toString() ?: download()
    }

    /** Downloads and extracts the platform release asset once, into
     * `~/.querycat/obscura/<version>/`. */
    private fun download(): String {
      val dir = Path.of(System.getProperty("user.home"), ".querycat", "obscura", VERSION)
      val binary = dir.resolve("obscura")
      if (binary.isExecutable()) {
        return binary.toString()
      }

      val os = System.getProperty("os.name").lowercase(Locale.ROOT)
      val arch = System.getProperty("os.arch").lowercase(Locale.ROOT)
      check(!os.contains("win")) {
        "Automatic Obscura download is not supported on Windows; install it and " +
          "put 'obscura' on the PATH, or set QUERYCAT_OBSCURA to the binary path"
      }
      val osPart = if (os.contains("mac")) "macos" else "linux"
      val archPart = if (arch.contains("aarch64") || arch.contains("arm")) "aarch64" else "x86_64"
      val asset = "obscura-$archPart-$osPart.tar.gz"
      val url = "https://github.com/h4ckf0r0day/obscura/releases/download/$VERSION/$asset"

      Files.createDirectories(dir)
      val archive = dir.resolve(asset)
      System.err.println("querycat: downloading Obscura $VERSION ($asset)...")
      val response = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.ALWAYS).build()
        .send(HttpRequest.newBuilder(URI.create(url)).build(),
          HttpResponse.BodyHandlers.ofFile(archive))
      if (response.statusCode() != 200) {
        throw IOException("Download failed with HTTP ${response.statusCode()}: $url")
      }
      val tar = ProcessBuilder("tar", "-xzf", archive.toString(), "-C", dir.toString())
        .inheritIO().start()
      if (tar.waitFor() != 0) {
        throw IOException("Failed to extract $archive")
      }
      Files.deleteIfExists(archive)

      // the executable may sit at the archive root or inside a subdirectory
      Files.walk(dir).use { files ->
        val found = files
          .filter { it.fileName.toString() == "obscura" && Files.isRegularFile(it) }
          .findFirst()
          .orElseThrow { IOException("No 'obscura' binary found in $dir") }
        found.toFile().setExecutable(true)
        if (found != binary) {
          Files.move(found, binary)
        }
      }
      return binary.toString()
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun waitForPort(port: Int, process: Process) {
      val deadline = System.currentTimeMillis() + 20_000
      while (System.currentTimeMillis() < deadline) {
        check(process.isAlive) { "obscura serve exited with code ${process.exitValue()}" }
        try {
          Socket("127.0.0.1", port).use { return }
        } catch (e: IOException) {
          Thread.sleep(100)
        }
      }
      process.destroy()
      throw IllegalStateException("obscura serve did not open port $port in time")
    }
  }

  override fun fetch(url: String, options: FetchOptions): Document {
    val cdp = client()
    val timeout = options.timeoutMillis.toLong()

    val targetId = cdp.send(CreateTarget("about:blank"), null, timeout)
    try {
      val sessionId = cdp.send(AttachToTarget(targetId), null, timeout)
      cdp.send(EnablePage(), sessionId, timeout)
      // register before navigating so a fast load cannot slip past us
      val loaded = cdp.expectEvent("Page.loadEventFired", sessionId)
      cdp.send(Navigate(url), sessionId, timeout)
      loaded.get(timeout, TimeUnit.MILLISECONDS)

      options.waitFor?.let { selector ->
        waitForSelector(
          cdp,
          sessionId,
          selector,
          options.waitTimeoutMillis?.toLong() ?: timeout,
          timeout)
      }

      // CSR pages may keep mutating the DOM after the load event; poll until
      // the serialized DOM is stable (or the budget runs out).
      var html = outerHtml(cdp, sessionId, timeout)
      val deadline = System.currentTimeMillis() + minOf(timeout, 3_000)
      while (System.currentTimeMillis() < deadline) {
        Thread.sleep(250)
        val next = outerHtml(cdp, sessionId, timeout)
        if (next == html) {
          break
        }
        html = next
      }
      return Jsoup.parse(html, url)
    } finally {
      cdp.send(CloseTarget(targetId), null, timeout)
    }
  }

  private fun outerHtml(cdp: CdpClient, sessionId: String, timeout: Long): String =
    cdp.send(Evaluate("document.documentElement.outerHTML"), sessionId, timeout)

  private fun waitForSelector(
    cdp: CdpClient,
    sessionId: String,
    selector: String,
    waitTimeout: Long,
    commandTimeout: Long,
  ) {
    val quotedSelector = MAPPER.writeValueAsString(selector)
    val expression = "document.querySelector($quotedSelector) !== null"
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitTimeout)
    while (true) {
      if (cdp.send(Evaluate(expression), sessionId, commandTimeout) == "true") {
        return
      }
      val remainingNanos = deadline - System.nanoTime()
      if (remainingNanos <= 0) {
        throw TimeoutException(
          "Timed out after $waitTimeout ms waiting for CSS selector: $selector")
      }
      val sleepMillis = minOf(
        100L,
        maxOf(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)))
      Thread.sleep(sleepMillis)
    }
  }
}
