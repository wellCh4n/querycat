package io.querycat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class FetchSchedulerTest {

  @Test fun runsOnVirtualThreadsAndRespectsLimit() {
    val active = AtomicInteger()
    val maxActive = AtomicInteger()
    val virtual = AtomicBoolean(true)
    val firstPairStarted = CountDownLatch(2)
    val release = CountDownLatch(1)
    val tasks = List(4) {
      {
        virtual.compareAndSet(true, Thread.currentThread().isVirtual)
        val current = active.incrementAndGet()
        maxActive.updateAndGet { previous -> maxOf(previous, current) }
        firstPairStarted.countDown()
        try {
          release.await(2, TimeUnit.SECONDS)
        } finally {
          active.decrementAndGet()
        }
        Unit
      }
    }
    val run = FutureTask(Callable { FetchScheduler.run(tasks, 2) })
    Thread.ofVirtual().start(run)

    try {
      assertTrue(firstPairStarted.await(1, TimeUnit.SECONDS))
      assertEquals(2, maxActive.get())
    } finally {
      release.countDown()
    }
    run.get(2, TimeUnit.SECONDS)
    assertTrue(virtual.get())
    assertEquals(2, maxActive.get())
  }
}
