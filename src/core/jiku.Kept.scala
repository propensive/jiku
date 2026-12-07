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

import proscenium.{List, Nil, `::`}
import soundness.*

// The stores which this process has read, each as it was when it was last read. A command in
// a daemon which has read a store before is given it again if no file of it has changed, and
// with it everything which was derived in it; if one has, the store is read again, and takes
// from the one before the dossier of each document whose records are the same.
//
// Only the last few stores to be read are kept, and each of those only for as long as the
// memory it takes is not wanted for anything else. A store is as large as all that has been
// derived in it, and a process which is asked about many stores in turn, as it is by a tool
// which looks at one store in a scratch copy for each question, would otherwise hold every one
// of them until its memory was full.
object Kept:
  private case class Entry(stamps: Disk.Stamps, store: Workspace)

  // How many stores are kept: the one being worked in, and one besides.
  final val limit: Int = 2

  // The stores kept, by their roots, the last to be read first.
  private var entries: List[(Text, java.lang.ref.SoftReference[Entry])] = Nil

  private def stamps(root: Text): Disk.Stamps raises Store.Error =
    Disk.stamps(t"$root/.jiku/config.tel", t"$root/.jiku/data")

  private def kept(root: Text): Optional[Entry] = synchronized:
    entries.filter(_(0) == root).head.let: (_, reference) => Optional(reference.get)

  // Keeps a store as the last to be read. The others are those read before it whose stores
  // are still there, as a scratch copy's soon is not, up to the limit.
  private def keep(root: Text, entry: Entry): Unit = synchronized:
    val others = entries.filter: (other, reference) =>
      other != root && reference.get != null &&
        safely(Disk.exists(t"$other/.jiku/config.tel")).or(false)

    entries = (root, java.lang.ref.SoftReference(entry)) :: others.excerpt(0, limit - 1)

  // The store beneath `root`, of which every record must be readable, as `Workspace.open`
  // gives it. The files are stamped before any is read, so one which changes while they are
  // read is read again by whatever opens the store next.
  def open(root: Text): Workspace raises Store.Error =
    val former = kept(root)

    val unchanged = former.let: entry =>
      if Disk.unchanged(entry.stamps) then entry else Unset

    unchanged.let(keep(root, _))

    unchanged.let(_.store).or:
      val found = stamps(root)
      val read = Workspace.open(root)
      val store = former.lay(read) { entry => read.sharing(entry.store) }
      keep(root, Entry(found, store))
      store

  // Keeps a store which has just been written, as what its files now hold.
  def hold(store: Workspace): Unit raises Store.Error =
    keep(store.root, Entry(stamps(store.root), store))

  // Keeps nothing: every store is read again by whatever next opens it.
  def clear(): Unit = synchronized { entries = Nil }
