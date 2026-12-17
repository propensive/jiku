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

import scala.annotation.tailrec

import proscenium.{List, Nil, `::`}
import soundness.*
import soundness.collationComparable
import soundness.collations.codepointCollation
import soundness.dysasymptotics.{linearEdit, linearSize}
import soundness.errorDiagnostics.emptyDiagnostics
import soundness.filesystemBackends.javaBaseFilesystem
import soundness.filesystemOptions.createParents
import soundness.filesystemOptions.deleteRecursively
import soundness.filesystemOptions.dereferenceSymlinks
import soundness.filesystemOptions.moveAtomically
import soundness.filesystemOptions.overwritePreexisting
import soundness.gitBackends.soundnessGit
import soundness.sortingAlgorithms.timsort
import soundness.systems.javaBaseSystem

// Following a git repository with an axis. A tag which the axis's pattern takes becomes a
// value, named by the start of its commit's hash and labelled with the tag, beneath the nearest
// value whose commit is an ancestor of it. A branch which the axis tracks has a value of its
// own name for what is not yet released on it. When a new tag is found on that branch, the
// branch's value becomes the tag's, with everything stored at it, and a new, empty value takes
// its place beneath: what was checked in since the last release is what was released. The tag
// is on the branch if the branch has it, here or as some remote has it, or if the commit which
// is checked out has it: the branch here need not be up to date, nor checked out.
object Sync:
  // What a sync needs of a repository: its tags and branches, each with its commit's hash,
  // the branch which is checked out, and whether one commit is an ancestor of another; and
  // each remote's branches, as they were last fetched, and the commit which is checked out.
  case class Refs
    ( tags:     List[(Text, Text)],
      branches: List[(Text, Text)],
      head:     Optional[Text],
      ancestor: (Text, Text) => Boolean,
      remotes:  List[(Text, Text, Text)] = Nil,
      tip:      Optional[Text]           = Unset ):

    // Every commit which is a tip of a branch of a name, with what has it there: the branch
    // itself first, then each remote's.
    def tips(name: Text): List[(Text, Text)] =
      val remote = remotes.filter(_(1) == name).map: (remote, branch, hash) =>
        (t"$remote/$branch", hash)

      branches.filter(_(0) == name) + remote

  // Whether a name is one the pattern takes: `*` stands for any run of characters.
  def takes(pattern: Text, name: Text): Boolean =
    def recur(parts: List[Text], rest: Text, first: Boolean): Boolean = parts match
      case part :: Nil =>
        if first then rest == part else rest.ends(part)

      case part :: tail =>
        if first then rest.starts(part) && recur(tail, rest.skip(part.length), false)
        else
          List.range(0, rest.length - part.length + 1).exists: index =>
            rest.skip(index).starts(part) && recur(tail, rest.skip(index + part.length), false)

      case _ =>
        true

    recur(pattern.cut(t"*"), name, true)

  // Runs a block with the references of the repository which the directory is in.
  def reading[result](directory: Text)(block: Refs => result)
  :   result raises Store.Error raises Workspace.Error =

    val missing = Workspace.Error(Workspace.Reason.Repository(t"there is none above $directory"))

    def found(current: Text): Text =
      if Disk.exists(t"$current/.git") then current
      else if current == t"" then abort(missing)
      else found(Disk.parent(current))

    val root = found(directory)

    mitigate:
      case error: Git.Error  => Workspace.Error(Workspace.Reason.Repository(Jiku.prose(error)))
      case error: Io.Error   => Workspace.Error(Workspace.Reason.Repository(Jiku.prose(error)))
      case error: Path.Error => Workspace.Error(Workspace.Reason.Repository(Jiku.prose(error)))

    . protect:
        Disk.local(root).open[Git.Worktree](): worktree ?=>
          val head = worktree.head().value match
            case Git.Head.Attached(branch, _) => branch.text
            case _                            => Unset

          val tip = worktree.head().value.commit.let(_.text)
          val tags = worktree.tags().value.to[List].map: (tag, hash) => (tag.text, hash.text)

          val branches = worktree.branches().value.to[List].map: (branch, hash) =>
            (branch.text, hash.text)

          // A remote's branch is `refs/remotes/<remote>/<branch>`, and either name may have
          // a `/` in it: the remote is the longest of the remotes' names which begins it.
          val remotes: List[(Text, Text, Text)] =
            val names = worktree.remotes().value.map(_.name)
            val prefix = t"refs/remotes/"

            worktree.refs().value.to[List].bind: (ref, hash) =>
              val name = ref.encode

              if !name.starts(prefix) then Nil else
                val rest = name.skip(prefix.length)

                val known = names.filter { remote => rest.starts(t"$remote/") }.fold(t""):
                  (longest, next) => if next.length > longest.length then next else longest

                val remote = if known != t"" then known else rest.cut(t"/") match
                  case first :: _ => first
                  case _          => rest

                val branch = rest.skip(remote.length + 1)
                if branch == t"" || branch == t"HEAD" then Nil
                else List((remote, branch, hash.text))

          // The history beneath every tag and branch is read once: each commit's parents. The
          // branches' histories are read whole; what a tag, a remote's branch or the commit
          // checked out adds is read a commit at a time.
          val others = tags.map(_(1)) + remotes.map(_(2)) + tip.lay(Nil)(List(_))
          val parents = scala.collection.mutable.HashMap[Text, scala.List[Text]]()

          branches.each: (branch, tip) =>
            if !parents.contains(tip) then
              worktree.log(Git.Revision.unsafe(tip)).value.each: commit =>
                parents(commit.commit.text) = commit.parents.stdlib.toList.map(_.text)

          others.each: hash =>
            val todo = scala.collection.mutable.Stack[Text](hash)

            @tailrec
            def explore(): Unit = if !todo.isEmpty then
              val next = todo.pop()

              if !parents.contains(next) then
                val above: scala.List[Text] = worktree.show(Git.Hash.unsafe(next)) match
                  case Git.Object.Commit(commit) => commit.parents.stdlib.toList.map(_.text)
                  case _                         => scala.Nil

                parents(next) = above
                above.foreach: parent => if !parents.contains(parent) then todo.push(parent)

              explore()

            explore()

          // Which of the tagged commits and branch tips each commit has beneath it, itself
          // included: a set of bits, made for each commit from its parents', parents first.
          val marked: scala.Array[Text] =
            (others.stdlib ++ branches.stdlib.map(_(1))).distinct.toArray

          val bit = scala.collection.mutable.HashMap[Text, Int]()
          marked.indices.foreach: index => bit(marked(index)) = index
          val words = (marked.length + 63)/64
          val beneath = scala.collection.mutable.HashMap[Text, scala.Array[Long]]()

          parents.keys.foreach: start =>
            val todo = scala.collection.mutable.Stack[(Text, Boolean)]((start, false))

            // A commit's bits are made once its parents' are, or once they are being made.
            def ready(parent: Text): Boolean = beneath.contains(parent) || !parents.contains(parent)

            @tailrec
            def explore(): Unit = if !todo.isEmpty then
              val (commit, expanded) = todo.pop()

              if !beneath.contains(commit) then
                val above = parents.getOrElse(commit, scala.Nil)

                if expanded || above.forall(ready) then
                  val bits = new scala.Array[Long](words)

                  above.foreach: parent =>
                    beneath.get(parent).foreach: theirs =>
                      bits.indices.foreach: word => bits(word) |= theirs(word)

                  bit.get(commit).foreach: index => bits(index/64) |= 1L << (index%64)
                  beneath(commit) = bits
                else
                  todo.push((commit, true))

                  above.foreach: parent =>
                    if !beneath.contains(parent) && parents.contains(parent)
                    then todo.push((parent, false))

              explore()

            explore()

          val known = scala.collection.mutable.HashMap[(Text, Text), Boolean]()

          def ancestor(upper: Text, lower: Text): Boolean =
            if upper == lower then true else
              (bit.get(upper), beneath.get(lower)) match
                case (Some(index), Some(bits)) => (bits(index/64) & (1L << (index%64))) != 0

                case _ =>
                  known.getOrElseUpdate
                    ( (upper, lower),
                      worktree.isAncestor(Git.Hash.unsafe(upper), Git.Hash.unsafe(lower)) )

          block(Refs(tags, branches, head, ancestor, remotes, tip))

  // The nearest of the axis's commits which are ancestors of a commit, or the commit itself if
  // `inclusive` is set: the root's name if there is none.
  private def nearest
    ( store: Workspace, entry: AxisEntry, hash: Text, refs: Refs, inclusive: Boolean, name: Text )
  :   Text raises Store.Error raises Workspace.Error raises Axis.Error =

    val above = entry.value.filter: value =>
      value.commit.let: commit =>
        (inclusive || commit != hash) && (commit == hash || refs.ancestor(commit, hash))

      . or(false)

    val nearest = above.filter: value =>
      !above.exists: other =>
        other.name != value.name &&
          refs.ancestor(value.commit.or(t""), other.commit.or(t"")) && other.commit != value.commit

    nearest match
      case value :: Nil => value.name
      case Nil          => entry.value.filter(_.parent.absent).head.let(_.name).or(t"")
      case _            => abort(Workspace.Error(Workspace.Reason.Lineage(name, entry.name)))

  // The store in which a value of an axis has another name: its records are moved, and the
  // values beneath it follow. The configuration is written if any record is moved, so that it
  // and the records agree; otherwise it is left for the caller to write.
  private[jiku] def rename
    ( store: Workspace, axis: Text, old: Text, name: Text, change: ValueEntry => ValueEntry )
  :   Workspace raises Store.Error raises Workspace.Error raises Axis.Error =

    // The value's directory is within the directory of each point which a point at the value
    // is within: at any depth, but never within a point's records, nor within another of its
    // own. No other value of the store has either name.
    def move(directory: Text): Unit =
      Disk.directories(directory).each: child =>
        val source = t"$directory/$child"

        if child == Store.folded(old) then
          def failed(error: fulminate.Error): Store.Error =
            Store.Error(Store.Reason.Access(source, Jiku.prose(error)))

          mitigate:
            case error: Io.Error   => failed(error)
            case error: Path.Error => failed(error)

          . protect:
              val target = Disk.local(t"$directory/${Store.folded(name)}")
              Disk.local(source).moveTo(target)

        else if child != Store.records then
          move(source)

    if old != name then move(store.data)

    val entries = store.settings.axis.map: entry =>
      if entry.name != axis then entry else
        entry.copy(value = entry.value.map: value =>
          if value.name == old then change(value.copy(name = name))
          else if value.parent == old then value.copy(parent = name)
          else value)

    def place(point: Point): Point =
      if point.coordinates.at(axis) == old then Point(point.coordinates.define(axis, name))
      else point

    val renamed = store.adopt(store.settings.copy(axis = entries), place)
    if old != name then renamed.inscribe() else renamed

  // The store in which an axis has one more value: the last of them, or the one before the
  // value named, since an axis's values are shown in the order in which it has them.
  private[jiku] def add
    ( store: Workspace, axis: Text, value: ValueEntry, before: Optional[Text] = Unset )
  :   Workspace raises Store.Error raises Workspace.Error raises Axis.Error =

    val entries = store.settings.axis.map: entry =>
      if entry.name != axis then entry else
        val values = before.lay(entry.value + List(value)): name =>
          entry.value.bind: other => if other.name == name then List(value, other) else List(other)

        entry.copy(value = values)

    store.adopt(store.settings.copy(axis = entries))

  private def git(store: Workspace, axis: Text)
  :   AxisEntry raises Store.Error raises Workspace.Error =

    val entry = store.entry(axis).or(abort(Store.Error(Store.Reason.Unknown(axis))))
    if entry.kind != t"git" then abort(Workspace.Error(Workspace.Reason.Kind(axis)))
    entry

  // The store after an axis has taken up the repository's new tags, and the branches named,
  // with a line for each thing done. With no branch named and none tracked, the branch which is
  // checked out is tracked.
  def apply(store: Workspace, axis: Text, refs: Refs, track: List[Text])
  :   (Workspace, List[Text]) raises Store.Error raises Workspace.Error raises Axis.Error =

    val entry = git(store, axis)
    val pattern = entry.pattern.or(t"*")
    // A tag of a commit older than the root's, where the root has one, is not followed.
    val base = entry.value.filter(_.parent.absent).head.let(_.commit)

    val tags =
      refs.tags.filter: (tag, hash) => takes(pattern, tag) && base.lay(true)(refs.ancestor(_, hash))
      . order(_(0))

    // A tag of a commit which is already a value is one more label for it.
    val labelled = entry.value.fold((store, List[Text]())): (state, value) =>
      val extra =
        tags.filter { (tag, hash) => value.commit == hash && !value.labels.has(tag) }.map(_(0))

      if extra.nil then state else
        val label = (value.labels + extra).join(t" ")
        val renamed = rename(state(0), axis, value.name, value.name, _.copy(label = label))
        (renamed, state(1) + extra.map { tag => t"$tag is another name for ${value.title}" })

    val commits = tags.map(_(1)).distinct.filter: hash => !entry.value.exists(_.commit == hash)

    // An ancestor before its descendants.
    def before(hash: Text): Int =
      commits.count: other => other != hash && refs.ancestor(other, hash)

    val ordered = commits.order(before(_))

    val tagged = ordered.fold(labelled): (state, hash) =>
      val (store, notes) = state
      val entry = git(store, axis)
      val label = tags.filter(_(1) == hash).map(_(0)).join(t" ")
      val title = label.cut(t" ").head
      val parent = nearest(store, entry, hash, refs, false, title)

      // The branches whose unreleased values are beneath that parent.
      val beside = entry.value.filter: value => value.branch.or(false) && value.parent == parent
      def beneath(tip: Text): Boolean = tip == hash || refs.ancestor(hash, tip)
      def behind(tip: Text): Boolean = tip == hash || refs.ancestor(tip, hash)

      // A branch whose unreleased value lies between that parent and this commit is released:
      // one which has the commit, here or as a remote has it. The branch here may be behind,
      // so the commit which is checked out will do as well, whose store this is: but only for
      // the one branch beneath that parent, and only if that branch is nowhere on another
      // course than the commit's.
      val released = beside.filter: value =>
        val named = refs.tips(value.name).map(_(1))

        named.exists(beneath) ||
          beside.size == 1 && !named.exists(!behind(_)) && refs.tip.lay(false)(beneath)

      def held(value: Text): Boolean = store.dossiers.values.to[List].exists: dossier =>
        dossier.folios.keys.to[List].exists: point => point.coordinates.at(axis) == value

      // A tag which no branch is released as is a value with nothing at it, before the branches
      // beneath its parent, as its commit is. If one of those holds anything, that is likely
      // what was tagged, and the sync says where it looked.
      def added: (Workspace, List[Text]) =
        val entry = ValueEntry(store.hashed(hash), parent, label = label, commit = hash)
        val note = t"added $title beneath ${store.title(axis, parent)}"

        val warnings = beside.filter { value => held(value.name) }.map: value =>
          val consulted = refs.tip.lay(Nil) { tip => List((t"HEAD", tip)) } + refs.tips(value.name)
          val places = consulted.map { (name, tip) => t"$name at ${tip.keep(12)}" }.join(t", ")
          val where = if consulted.nil then t"no branch of that name was found" else t"with $places"

          t"warning: $title is empty, beside ${value.name} which holds text: ${hash.keep(12)} was "+
            t"not found to be on ${value.name}, $where"

        (add(store, axis, entry, beside.head.let(_.name)), notes + List(note) + warnings)

      released.head.lay(added): branch =>
        val name = store.hashed(hash)

        val renamed =
          rename(store, axis, branch.name, name,
              _.copy(label = label, commit = hash, branch = Unset))

        val fresh = add(renamed, axis, ValueEntry(branch.name, name, branch = true))
        val note = t"released ${branch.name} as $title; ${branch.name} now follows $title"

        val caution = t"warning: everything checked in at ${branch.name} is now part of $title"
        val warning = if held(branch.name) then List(caution) else Nil

        (fresh, notes + List(note) + warning)

    // An axis with a source has commits for its values, and a branch is not one.
    val sourced = entry.source.present
    if sourced && !track.nil then abort(Workspace.Error(Workspace.Reason.Sourced(axis)))
    val tracked = git(tagged(0), axis).value.filter(_.branch.or(false)).map(_.name)

    val wanted =
      if sourced then Nil
      else if track.nil && tracked.nil then refs.head.lay(Nil)(List(_))
      else track

    val synced = wanted.filter(!tracked.has(_)).fold(tagged): (state, branch) =>
      val (store, notes) = state
      if !Store.valid(branch) then abort(Workspace.Error(Workspace.Reason.Name(branch)))

      store.owner(branch).let: other =>
        abort(Workspace.Error(Workspace.Reason.ValueExists(other.name, branch)))

      def unknown: Nothing = abort(Workspace.Error(Workspace.Reason.Branch(branch)))

      // The branch's tip is the furthest on of those it has, here and at each remote, and of
      // the commit checked out if that is on it: the branch's own, here, if none is.
      val here = if refs.head == branch then refs.tip.lay(Nil)(List(_)) else Nil
      val tips = refs.tips(branch).map(_(1)) + here

      val furthest = tips.filter: tip =>
        !tips.exists { other => other != tip && !refs.ancestor(other, tip) }

      val tip = furthest.head.or(tips.head.or(unknown))

      val parent = nearest(store, git(store, axis), tip, refs, true, branch)

      ( add(store, axis, ValueEntry(branch, parent, branch = true)),
        notes + List(t"tracking $branch beneath ${store.title(axis, parent)}") )

    // The configuration is written once, with everything which was done.
    if synced(0).settings != store.settings then synced(0).inscribe()
    synced

  // The store in which a tag is a value beneath a parent which is given, for a tag whose
  // nearest ancestor a sync could not choose.
  def pin(store: Workspace, axis: Text, tag: Text, parent: Text, refs: Refs)
  :   Workspace raises Store.Error raises Workspace.Error raises Axis.Error =

    val entry = git(store, axis)

    val hash =
      refs.tags.filter(_(0) == tag).head.let(_(1)).or(abort(Store.Error(Store.Reason.Unknown(tag))))

    val above = store.named(axis, parent).or(abort(Store.Error(Store.Reason.Unknown(parent))))

    if entry.value.exists(_.commit == hash)
    then abort(Workspace.Error(Workspace.Reason.ValueExists(axis, tag)))

    val beside = entry.value.filter { value => value.branch.or(false) && value.parent == above }
    val pinned = ValueEntry(store.hashed(hash), above, label = tag, commit = hash)
    add(store, axis, pinned, beside.head.let(_.name)).inscribe()
