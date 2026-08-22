package io.querycat

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/** Runs page loads with a per-query concurrency limit. */
internal object FetchScheduler {

  private val threadFactory = Thread.ofVirtual().name("querycat-fetch-", 0).factory()

  fun run(tasks: List<() -> Unit>, maxConcurrency: Int) {
    require(maxConcurrency > 0) { "maxConcurrency must be greater than zero" }
    if (tasks.size < 2 || maxConcurrency == 1) {
      tasks.forEach { it() }
      return
    }

    val concurrency = minOf(tasks.size, maxConcurrency)
    Executors.newFixedThreadPool(concurrency, threadFactory).use { executor ->
      val futures = tasks.map { task -> executor.submit(Callable { task() }) }
      for (future in futures) {
        try {
          future.get()
        } catch (e: ExecutionException) {
          throw e.cause ?: e
        }
      }
    }
  }
}
