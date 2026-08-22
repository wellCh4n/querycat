package io.querycat

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MainTest {

  @Test fun queryTasksRunOnVirtualThreads() {
    val virtual = Main.runOnVirtualThread { Thread.currentThread().isVirtual }

    assertTrue(virtual)
  }
}
