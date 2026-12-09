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

import proscenium.List
import soundness.*
import soundness.dysasymptotics.linearSize
import soundness.errorDiagnostics.emptyDiagnostics

// What a daemon holds after each of a run of calls, each made from a copy of one store in a
// directory of its own, as a tool makes them which looks at a store in scratch views of it:
// `java -Xmx<size> -cp <test jar> jiku.retention <store's home> <copies> <axis> <value>…`.
// Each call is an export along the axis, of what changes there, at the next of the values in
// turn, as `jiku export <directory> <value> --along <axis> --changes` does it. The heap in use
// is given after a collection, so it is what the process could not give up without being asked
// to.
@main
def retention(home: String, copies: Int, axis: String, values: String*): Unit =
  import strategies.throwUnsafely
  import threads.virtualThreads
  import probates.cancelProbate
  import java.nio.file as jnf

  def say(text: String): Unit = java.lang.System.out.nn.println(text)
  def megabytes(bytes: Long): String = (bytes/1048576L).toString+" MB"
  val runtime = java.lang.Runtime.getRuntime.nn

  def used(): Long =
    java.lang.System.gc()
    runtime.totalMemory - runtime.freeMemory

  // A copy of the store's own directory, beneath a new one.
  def copy(): Text =
    val source = jnf.Paths.get(home, ".jiku").nn
    val root = jnf.Files.createTempDirectory("jiku-retention").nn
    val target = root.resolve(".jiku").nn

    jnf.Files.walk(source).nn.forEach: path =>
      val place = target.resolve(source.relativize(path).nn.toString).nn
      val work = source.relativize(path).nn.startsWith("work")

      if !work then
        if jnf.Files.isDirectory(path) then jnf.Files.createDirectories(place)
        else jnf.Files.copy(path, place)

    root.toString.tt

  def discard(root: Text): Unit =
    jnf.Files.walk(jnf.Paths.get(root.s)).nn.sorted(java.util.Comparator.reverseOrder()).nn
    . forEach(jnf.Files.delete(_))

  def call(root: Text, round: Int): Int =
    val opened = Sourcing.viewing(Kept.open(root))
    val terms = if values.isEmpty then List[Text]() else List(values(round%values.length).tt)
    val (store, point) = Sourcing.locate(opened, Worktree.view(opened), terms)
    supervise(Worktree.publish(store, point, axis.tt, t"$root/out", false, true)).size

  say("the heap may grow to "+megabytes(runtime.maxMemory))

  List.range(0, copies).each: round =>
    val root = copy()
    val start = java.lang.System.nanoTime
    val count = call(root, round)
    val time = (java.lang.System.nanoTime - start)/1000000L
    discard(root)
    say("call "+(round + 1).toString+": "+count.toString+" values in "+time.toString+" ms; "+
        megabytes(used())+" in use after it")
