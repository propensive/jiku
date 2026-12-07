                                                                                                  /*
┏━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┓
┃                                                                                                  ┃
┃    Jiku, version 0.1.0.                                                                          ┃
┃    © Copyright 2026 Jon Pretty, Propensive OÜ.                                                   ┃
┃                                                                                                  ┃
┃    Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file     ┃
┃    except in compliance with the License. You may obtain a copy of the License at                ┃
┃                                                                                                  ┃
┃        https://www.apache.org/licenses/LICENSE-2.0                                               ┃
┃                                                                                                  ┃
┃    Unless required by applicable law or agreed to in writing,  software distributed under the    ┃
┃    License is distributed on an "AS IS" BASIS,  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND,    ┃
┃    either express or implied. See the License for the specific language governing permissions    ┃
┃    and limitations under the License.                                                            ┃
┃                                                                                                  ┃
┗━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━┛
                                                                                                  */
package jiku

import soundness.*

// The memory of the process, which is one that stays, and runs every command. A process whose
// memory is all in use does not fail in any one way: whichever of its threads next asks for
// memory fails, and those may be the ones which would have said so, so that a command is left
// with no answer, or with none that names the cause. The memory is therefore watched, and a
// process which is found to be nearly out of it says so to every command it is running, and
// ends, while it still can; the next command starts another.
object Heap:
  import java.lang.management as jlm

  // How much of the heap may still be in use after a collection: beyond it, what is left is
  // too little to be sure of finishing anything in.
  private val limit: Double = 0.9

  // How each command which is running is told that the process has run out of memory.
  private val running = scala.collection.concurrent.TrieMap[AnyRef, Text => Unit]()
  private val watched = java.util.concurrent.atomic.AtomicBoolean(false)
  private val ended = java.util.concurrent.atomic.AtomicBoolean(false)

  // Memory which is given up when the process has run out of it, so that saying so needs none.
  @volatile private var reserve: scala.Array[Byte] | Null = new scala.Array[Byte](1 << 20)

  // The heap's limit, in megabytes.
  def size: Long = java.lang.Runtime.getRuntime.nn.maxMemory/1048576L

  // What a command is told when the process which runs it has run out of memory.
  def notice: Text =
    t"jiku: ${Jiku.bolt(6, 3).label} the background process ran out of memory, with a heap of "+
      t"$size MB, and has been stopped\n  the next command starts another; "+
      t"JIKU_JAVA_OPTIONS=-Xmx<size>, set when one starts, gives it a larger heap"

  // The pools of the heap whose use after a collection can be watched, and which have a limit:
  // those which hold what has lasted.
  private def pools: scala.List[jlm.MemoryPoolMXBean] =
    import scala.jdk.CollectionConverters.*

    jlm.ManagementFactory.getMemoryPoolMXBeans.nn.asScala.toList.filter: pool =>
      pool.getType == jlm.MemoryType.HEAP && pool.isCollectionUsageThresholdSupported &&
        pool.getUsage.nn.getMax > 0

  private def full(pool: jlm.MemoryPoolMXBean): Boolean =
    val usage = pool.getUsage.nn
    usage.getUsed > usage.getMax*limit

  // Runs a command's work, during which it is told if the process runs out of memory.
  def attending[result](tell: Text => Unit)(block: => result): result =
    val key = new AnyRef
    running(key) = tell
    try block finally running.remove(key)

  // Begins the watch, once in the life of the process.
  def watch(): Unit = if !watched.getAndSet(true) then
    pools.foreach: pool =>
      pool.setCollectionUsageThreshold((pool.getUsage.nn.getMax*limit).toLong)

    jlm.ManagementFactory.getMemoryMXBean.nn match
      case emitter: javax.management.NotificationEmitter =>
        val listener: javax.management.NotificationListener = (notification, handback) =>
          val kind = jlm.MemoryNotificationInfo.MEMORY_COLLECTION_THRESHOLD_EXCEEDED
          if notification.nn.getType == kind then relieve()

        emitter.addNotificationListener(listener, null, null)

      case _ =>
        ()

  // What is done when a collection has left the heap nearly full. The stores which are kept
  // are the most of what the process holds between commands, so they are given up first; if
  // the heap is still nearly full after another collection, it is the commands now running
  // which fill it, and the process ends.
  private def relieve(): Unit =
    Kept.clear()
    java.lang.System.gc()
    if pools.exists(full(_)) then exhausted()

  // Tells every command which is running that the process has run out of memory, and ends
  // the process.
  def exhausted(): Unit = if !ended.getAndSet(true) then
    reserve = null
    val text = notice

    running.values.foreach: tell =>
      try tell(text) catch case error: Throwable => ()

    // What was said is on its way to each command before the process is gone.
    try Thread.sleep(250) catch case error: Throwable => ()
    java.lang.System.exit(2)
