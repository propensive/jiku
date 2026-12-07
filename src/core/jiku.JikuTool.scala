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

// `soundness` re-exports Proscenium's collections, but an exported opaque type does not carry its
// companion's extensions into implicit scope, so the collection types come straight from
// Proscenium, as the Soundness modules themselves do.
import proscenium.{List, Nil, `::`}
import soundness.*
import soundness.dysasymptotics.linearSize
import soundness.errorDiagnostics.emptyDiagnostics
import soundness.executives.completionsExecutive
import soundness.interpreters.posixInterpreter
import soundness.systems.javaBaseSystem
import soundness.threads.virtualThreads

// The command-line interface. Ethereal serves tab-completions by re-running this dispatch in
// completion mode, where the `execute` blocks are never run, so everything the shell can offer —
// every flag and every suggestion — is read outside `execute`.
object JikuTool:
  private val StoreGroup = CommandGroup(t"The store")
  private val TreeGroup = CommandGroup(t"The working tree")
  private val WorkGroup = CommandGroup(t"The work to do")
  private val ToolGroup = CommandGroup(t"The tool")

  private val TodoCommand =
    Subcommand
      ( t"todo", t"list what is to be translated or checked, where best to do it: [<value>…]",
        group = WorkGroup )

  private val GridCommand =
    Subcommand
      ( t"grid", t"show the work at every pair of values of two axes: [<axis> [<axis>]]",
        group = WorkGroup )

  private val InitCommand =
    Subcommand
      ( t"init", t"create a store here, with its working tree in <directory>",
        group = StoreGroup )

  private val AxisCommand =
    Subcommand(t"axis", t"list the axes, or add an axis or a value", group = StoreGroup)

  private val AddCommand = Subcommand(t"add", t"add an axis: <axis> <root value> [<tag pattern>]")
  private val ValueCommand = Subcommand(t"value", t"add a value: <axis> <value> [<parent>]")

  private val WorkingCommand =
    Subcommand(t"working", t"make a value the one the live tree holds: <axis> <value>")

  private val PreferCommand =
    Subcommand(t"prefer", t"choose what a stale hunk shows: <axis> own|parent")

  private val ExportCommand =
    Subcommand
      ( t"export", t"write the plain documents at a point: <directory> [<value>…]",
        group = StoreGroup )

  private val ConfirmCommand =
    Subcommand
      ( t"confirm", t"mark stale passages as checked, unchanged: [<path>…]",
        group = TreeGroup )

  private val SyncCommand =
    Subcommand
      ( t"sync", t"take up the repository's new tags as values: [<branch>…]",
        group = StoreGroup )

  private val RefCommand =
    Subcommand
      ( t"ref", t"change what each document is shown beside: --none, --parent or <from>[..<to>]",
        group = TreeGroup )

  private val UpdateCommand =
    Subcommand
      ( t"update", t"bring the working tree up to a store which has changed beneath it",
        group = TreeGroup )

  private val DiffCommand =
    Subcommand(t"diff", t"show the edits which are not checked in: [<path>…]", group = TreeGroup)

  private val InstallCommand =
    Subcommand(t"install", t"install tab-completions into the shell", group = ToolGroup)

  private val RestartCommand =
    Subcommand
      ( t"restart", t"stop the background process, so that the next command starts another",
        group = ToolGroup )

  // `upgrade` is always accepted, but offered only while a newer release is known: its hidden
  // twin is what the dispatch matches otherwise (see `SelfUpgrade`).
  private val upgradeText: Text = t"replace this executable with the newest release"
  private val UpgradeCommand = Subcommand(t"upgrade", upgradeText, group = ToolGroup)

  private val HiddenUpgrade =
    Subcommand(t"upgrade", upgradeText, group = ToolGroup, hidden = true)

  private val CheckCommand =
    Subcommand(t"check", t"verify everything the store holds", group = StoreGroup)

  private val MigrateCommand =
    Subcommand
      ( t"migrate", t"make a store of an earlier format one of this format", group = StoreGroup )

  private val CatCommand =
    Subcommand(t"cat", t"print a document: <path> [<value>…]", group = StoreGroup)

  private val CheckoutCommand =
    Subcommand
      ( t"checkout", t"make the working tree the documents at the values given",
        group = TreeGroup )

  private val StatusCommand =
    Subcommand
      ( t"status", t"show what is not checked in, and what wants attention: [<value>…]",
        group = TreeGroup )

  private val CheckinCommand =
    Subcommand(t"checkin", t"store the edited documents: [<path>…]", group = TreeGroup)

  private val EditCommand =
    Subcommand
      ( t"edit", t"edit a document at a point, and store the result: <path> [<value>…]",
        group = TreeGroup )

  private val LiveCommand =
    Subcommand
      ( t"live", t"say where the live tree is, or make a directory the live tree: [<directory>]",
        group = TreeGroup )

  private val TagCommand =
    Subcommand
      ( t"tag", t"store the live tree at the working value, and release it: [<name>]",
        group = TreeGroup )

  private val HelpFlag =
    Flag[Unit](t"help", false, List('h'), t"describe the available subcommands and options")

  private val VersionFlag = Flag[Unit](t"version", false, Nil, t"say which version this is")

  private val LanguageFlag =
    Flag[Unit](t"language", false, Nil, t"the axis's values are languages and their dialects")

  private val GitFlag =
    Flag[Unit](t"git", false, Nil, t"the axis's values are the repository's tags and branches")

  private val SourceFlag =
    Flag[Unit](t"source", false, Nil, t"the axis's values are commits, whose trees are its content")

  private val ForceFlag =
    Flag[Unit](t"force", false, List('f'), t"discard the edits which are not checked in")

  private val IndirectFlag =
    Flag[Unit]
      ( t"indirect", false, List('i'),
        t"show each document beside its storage parent's, every line with a sigil" )

  private val DirectFlag =
    Flag[Unit](t"direct", false, List('d'), t"show each document as its plain content")

  private val NoneFlag =
    Flag[Unit](t"none", false, Nil, t"show each document alone, as its plain content")

  private val ParentFlag =
    Flag[Unit](t"parent", false, Nil, t"show each document beside its storage parent's")

  private val OnlyFlag =
    Flag[Text](t"only", false, Nil, t"reach only the points with this point's value on the axis")

  private val SinceFlag =
    Flag[Text]
      ( t"since", false, Nil, t"store the edit at this ancestor value, and reach all below it" )

  private val OriginFlag =
    Flag[Text]
      ( t"origin", false, Nil,
        t"store each change at the value of the axis which first had the lines it changes" )

  private val AlongFlag =
    Flag[Text]
      ( t"along", false, Nil,
        t"export at every value of the axis, each into a directory of its name" )

  private val LiveFlag =
    Flag[Text]
      ( t"live", false, Nil,
        t"the directory in which the documents are written, and from which they are stored" )

  private val valueFlags: List[Flag] = List(OnlyFlag, SinceFlag, OriginFlag, AlongFlag, LiveFlag)

  private val StrictFlag =
    Flag[Unit]
      ( t"strict", false, Nil,
        t"refuse while any document has stale, conflicting or untranslated lines" )

  private val ChangesFlag =
    Flag[Unit]
      ( t"changes", false, Nil,
        t"with --along, write at each value only the documents which differ from its parent's" )

  private val TakeFlag =
    Flag[Unit]
      ( t"checkout", false, List('c'),
        t"check out the first point listed, in the view which shows its work" )

  private val RemoveFlag =
    Flag[Unit](t"remove", false, Nil, t"delete, at this point, the documents which are missing")

  private val DryRunFlag =
    Flag[Unit](t"dry-run", false, List('n'), t"say what would be stored, and store nothing")

  private val AllFlag =
    Flag[Unit](t"all", false, List('a'), t"report on every point, not only the one checked out")

  object UsageError extends Status(1, t"the command was not invoked correctly")
  object Refused extends Status(2, t"the store or the working tree did not allow the command")

  // A command whose work runs out of memory says so, and the process which ran it ends: the
  // command ends with it, with the status the launcher gives one whose process has gone.
  private def exhausted()(using Stdio): Refused.type =
    Kept.clear()
    Err.println(Heap.notice)
    Heap.exhausted()
    Refused

  // What becomes of an error which nothing else has caught: its stack trace, but for the
  // process having run out of memory, which is said as it is wherever it is found.
  private given backstop: Backstop = new Backstop:
    def handle(error: Throwable)(using Stdio): Exit = error match
      case _: OutOfMemoryError =>
        exhausted()
        Exit.Fail(2)

      case _ =>
        soundness.backstops.stackTraceBackstop.handle(error)

  // `arguments` carries flags alongside operands, so the operands are those which do not look
  // like flags.
  private def operands(arguments: List[Argument]): List[Argument] =
    arguments.filter(!_().starts(t"-"))

  private type Posix = Interpreter { type Topic = Commandline }

  // The interpreter gives a flag every argument which follows it, up to the next flag. Each of
  // Jiku's flags which takes a value takes one, so the rest are the command's operands.
  private def surplus(using cli: Cli, interpreter: Posix): List[Argument] =
    val commandline = interpreter.interpret(cli.arguments)
    valueFlags.bind: flag => List.from(interpreter.find(commandline, flag).stdlib.toList.drop(1))

  // The value of a flag which takes one. Reading it registers the flag, which is what puts it
  // among the command's completions, so it is read outside `execute`.
  private def valued(flag: Flag of Text, label: Text)(using cli: Cli, interpreter: Posix)
  :   Optional[Text] =

    given (Text is Interpretable) = new Interpretable:
      type Self = Text
      override def placeholder: Optional[Text] = label

      def interpret(arguments: List[Argument]): Optional[Text] =
        arguments.stdlib.headOption.map(_()).getOrElse(Unset)

    flag().value.or:
      val commandline = interpreter.interpret(cli.arguments)
      interpreter.find(commandline, flag).stdlib.toList.headOption.map(_()).getOrElse(Unset)

  private given Text is Suggestible = Suggestion(_)

  // The values a point may be moved to, for the shell to offer; none where there is no store.
  private def values(using Cli): List[Text] =
    safely(Workspace.settings(Workspace.find(here))).lay(Nil): settings =>
      settings.axis.bind(_.value).bind: value => value.name :: value.labels

  // The command dispatch. The `@main` entry point and burdock's `externalize` wrapper live alone
  // in the `launcher` module, which depends on this module as a published coordinate.
  def run(): Unit = cli:
    val help = HelpFlag().present
    val version = VersionFlag().present
    val upgrade = if SelfUpgrade.available.present then UpgradeCommand else HiddenUpgrade

    // What the launcher did with an upgrade staged earlier, and the daily check for a newer
    // release: for a command which is run, and never for a tab-completion.
    summon[Cli] match
      case _: Invocation =>
        Heap.watch()
        SelfUpgrade.report()
        SelfUpgrade.check()

      case _ =>
        ()

    arguments match
      case _ if version =>
        execute:
          Out.println(t"jiku ${SelfUpgrade.current.or(t"of an unknown version")}")
          Exit.Ok

      case _ if help =>
        val topic = operands(arguments).head.let(_())

        execute:
          topic.let(manual(_)).or(Nil) match
            case Nil   => Out.println(resident.help())
            case lines => lines.each(Out.println(_))

          Exit.Ok

      case InitCommand() :: rest =>
        val live = valued(LiveFlag, t"directory")
        val extra = surplus

        // The operands are those which are not the value of the flag.
        def named: List[Text] =
          (operands(rest).filter { argument => live.lay(true)(_ != argument()) } + extra).map(_())
          . distinct

        execute(attempt(init(named, live)))

      case AxisCommand() :: AddCommand() :: rest =>
        val language = LanguageFlag().present
        val git = GitFlag().present
        val source = SourceFlag().present
        val kind = if git || source then t"git" else if language then t"language" else t"custom"

        // The repository `.` is the one the store is in.
        def from(repository: Optional[Text], prefix: Optional[Text]): SourceEntry =
          SourceEntry(repository.let { path => if path == t"." then Unset else path }, prefix)

        execute:
          operands(rest).map(_()) match
            case axis :: value :: Nil if source =>
              attempt(addAxis(axis, value, kind, Unset, from(Unset, Unset)))

            case axis :: value :: repository :: Nil if source =>
              attempt(addAxis(axis, value, kind, Unset, from(repository, Unset)))

            case axis :: value :: repository :: prefix :: Nil if source =>
              attempt(addAxis(axis, value, kind, Unset, from(repository, prefix)))

            case axis :: value :: Nil =>
              attempt(addAxis(axis, value, kind, Unset))

            case axis :: value :: pattern :: Nil if git =>
              attempt(addAxis(axis, value, kind, pattern))

            case _ =>
              usage(axisSynopsis)

      case AxisCommand() :: ValueCommand() :: rest =>
        execute:
          operands(rest).map(_()) match
            case axis :: value :: Nil           => attempt(addValue(axis, value, Unset))
            case axis :: value :: parent :: Nil => attempt(addValue(axis, value, parent))
            case _                              => usage(valueSynopsis)

      case AxisCommand() :: WorkingCommand() :: rest =>
        execute:
          operands(rest).map(_()) match
            case axis :: value :: Nil => attempt(working(axis, value))
            case _                    => usage(t"jiku axis working <axis> <value>")

      case AxisCommand() :: PreferCommand() :: rest =>
        execute:
          operands(rest).map(_()) match
            case axis :: t"own" :: Nil    => attempt(prefer(axis, false))
            case axis :: t"parent" :: Nil => attempt(prefer(axis, true))
            case _                        => usage(t"jiku axis prefer <axis> own|parent")

      case AxisCommand() :: _ =>
        execute(attempt(axes()))

      case SyncCommand() :: rest =>
        execute(attempt(sync(operands(rest).map(_()))))

      case RefCommand() :: rest =>
        val none = NoneFlag().present
        val parent = ParentFlag().present

        execute:
          operands(rest).map(_()) match
            case Nil if none != parent => attempt(refer(Unset, parent))
            case change :: Nil         => attempt(refer(change, false))
            case _                     => usage(t"jiku ref --none | --parent | <from>[..<to>]")

      case UpdateCommand() :: _ =>
        execute(attempt(update()))

      case DiffCommand() :: rest =>
        execute(attempt(diff(operands(rest).map(_()))))

      case RestartCommand() :: _ =>
        execute:
          Out.println(t"The background process is stopped; the next command starts another")
          resident.retire()
          Exit.Ok

      case InstallCommand() :: _ =>
        execute(install())

      case upgrade() :: _ =>
        execute(SelfUpgrade.upgrade())

      case ExportCommand() :: rest =>
        val strict = StrictFlag().present
        val changes = ChangesFlag().present
        val along = valued(AlongFlag, t"axis")
        val extra = surplus

        // The operands are those which are not the value of the flag.
        def named: List[Text] =
          (operands(rest).filter { argument => along.lay(true)(_ != argument()) } + extra).map(_())
          . distinct

        execute:
          named match
            case directory :: values if along.present || !changes =>
              attempt(publish(directory, values, strict, along, changes))

            case _ =>
              usage(exportSynopsis)

      case ConfirmCommand() :: rest =>
        execute(attempt(confirm(operands(rest).map(_()))))

      case CheckCommand() :: _ =>
        execute(attempt(check()))

      case MigrateCommand() :: _ =>
        execute(attempt(migrate()))

      case CatCommand() :: rest =>
        execute:
          operands(rest).map(_()) match
            case path :: values => attempt(cat(path, values))
            case _              => usage(t"jiku cat <path> [<value>…]")

      case CheckoutCommand() :: rest =>
        val force = ForceFlag().present
        val indirect = IndirectFlag().present
        val direct = DirectFlag().present
        val offered = values
        operands(rest).each(_.select(offered))
        execute(attempt(checkout(operands(rest).map(_()), force, indirect, direct)))

      case StatusCommand() :: rest =>
        val all = AllFlag().present
        val offered = values
        operands(rest).each(_.select(offered))
        execute(attempt(status(operands(rest).map(_()), all)))

      case TodoCommand() :: rest =>
        val take = TakeFlag().present
        val offered = values
        operands(rest).each(_.select(offered))
        execute(attempt(todo(operands(rest).map(_()), take)))

      case GridCommand() :: rest =>
        val found = safely(Workspace.settings(Workspace.find(here)))
        val offered = found.lay(Nil)(_.axis.map(_.name))
        operands(rest).each(_.select(offered))
        execute(attempt(grid(operands(rest).map(_()))))

      case CheckinCommand() :: rest =>
        val remove = RemoveFlag().present
        val dry = DryRunFlag().present
        val only = valued(OnlyFlag, t"axis")
        val since = valued(SinceFlag, t"value")
        val origin = valued(OriginFlag, t"axis")
        val taken = List(only, since, origin).sweep { case value: Text => value }
        val extra = surplus

        // The paths are the operands which are not the value of a flag.
        def paths: List[Text] =
          (operands(rest).filter { argument => !taken.has(argument()) } + extra).map(_()).distinct

        val reach: Optional[Worktree.Reach] = taken match
          case Nil      => Worktree.Reach.Below

          case _ :: Nil =>
            only.let(Worktree.Reach.Only(_)).or(since.let(Worktree.Reach.Since(_)))
            . or(origin.let(Worktree.Reach.Origin(_)))

          case _        => Unset

        execute:
          def run(reach: Worktree.Reach): Refused.type | UsageError.type | Exit =
            attempt(checkin(paths, remove, dry, reach))

          reach.lay(usage(checkinSynopsis))(run(_))

      case EditCommand() :: rest =>
        val offered = values
        operands(rest).each(_.select(offered))

        execute:
          operands(rest).map(_()) match
            case path :: values => attempt(edit(path, values))
            case _              => usage(t"jiku edit <path> [<value>…]")

      case LiveCommand() :: rest =>
        execute:
          operands(rest).map(_()) match
            case Nil              => attempt(live(Unset))
            case directory :: Nil => attempt(live(directory))
            case _                => usage(t"jiku live [<directory>]")

      case TagCommand() :: rest =>
        val remove = RemoveFlag().present
        val dry = DryRunFlag().present

        execute:
          operands(rest).map(_()) match
            case Nil         => attempt(tag(Unset, remove, dry))
            case name :: Nil => attempt(tag(name, remove, dry))
            case _           => usage(t"jiku tag [<name>] [--remove] [--dry-run]")

      case Nil =>
        execute:
          Out.println(resident.help())
          Exit.Ok

      case _ =>
        execute:
          Err.println(t"jiku: ${Jiku.bolt(6, 1).label} unrecognised command")
          Out.println(resident.help())
          UsageError

  private val valueSynopsis: Text = t"jiku axis value <axis> <value> [<parent>]"

  private val checkinSynopsis: Text =
    t"jiku checkin [<path>…] [--only <axis> | --since <value> | --origin <axis>]"

  // What `--help` says of a command: how it is written, and what it does.
  private val axisSynopsis: Text =
    val kinds = t"--language | --git [<tag pattern>] | --source [<repository> [<prefix>]]"
    t"jiku axis add <axis> <root value> [$kinds]"

  private def manual(command: Text): List[Text] = command match
    case t"init" =>
      List
        ( t"jiku init [<directory>] [--live <directory>]",
          t"",
          t"Creates a store in .jiku/ here, whose working tree is <directory>, or docs/. The",
          t"working tree is added to .gitignore; .jiku/ is to be committed.",
          t"",
          t"With --live, the documents being written are in a directory of their own, which is",
          t"committed and edited freely, and `jiku tag` stores them. The working tree, in",
          t"which any other point is checked out, is then .jiku/work/tree unless one is named." )

    case t"edit" =>
      List
        ( t"jiku edit <path> [<value>…]",
          t"",
          t"Opens a document in an editor, as it is at the point checked out moved to the values",
          t"given, and stores what the editor leaves, as `jiku checkin` would. A document",
          t"which derives from another is shown as an indirect view, in which a `? ` line is",
          t"translated by adding `+ ` lines beneath it. The working tree has no part in it. The",
          t"editor is $$VISUAL, or $$EDITOR, or vi. If what is left cannot be stored, it is kept,",
          t"and `jiku edit` opens it again." )

    case t"live" =>
      List
        ( t"jiku live [<directory>]",
          t"",
          t"Says where the live tree is, and which point's documents it holds; or makes a",
          t"directory, relative to the store's, the live tree. Whatever there differs from what",
          t"the store has at that point is an edit, which `jiku status` shows and `jiku",
          t"tag` stores. The point is the working value, on its axis: the one which `jiku axis",
          t"working` names or, failing that, the one unreleased value of an axis which follows",
          t"the git repository." )

    case t"tag" =>
      List
        ( t"jiku tag [<name>] [--remove] [--dry-run]",
          t"",
          t"Stores the documents of the live tree at the working value, so that every point",
          t"below it follows, and says how the work at each has changed. A document which is",
          t"missing from the tree is deleted only with --remove. --dry-run stores nothing.",
          t"",
          t"With a name, the working value is then released: it takes the name, with everything",
          t"stored at it, and a new working value of its former name begins beneath it. On an",
          t"axis which follows the git repository, a release is a tag there, and `jiku sync`",
          t"takes it up." )

    case t"axis" =>
      List
        ( t"jiku axis",
          t"jiku axis add <axis> <root value> [--language | --git [<tag pattern>]]",
          t"jiku axis add <axis> <commit> --source [<repository> [<prefix>]]",
          t"jiku axis value <axis> <value> [<parent>]",
          t"jiku axis prefer <axis> own|parent",
          t"jiku axis working <axis> <value>",
          t"",
          t"Lists the axes and their values; adds an axis, or a value beneath another; or chooses",
          t"whether a stale passage on an axis shows its own lines or those it would replace.",
          t"On a language axis, a value with another language code translates its parent.",
          t"`working` makes a value the one whose documents the live tree holds.",
          t"",
          t"With --source, the axis's values are commits of a git repository: the one the store",
          t"is in, or the one at <repository>. What a commit has beneath <prefix>, or in its",
          t"whole tree, is the content at that commit, and the store holds only what is checked",
          t"in at the values of the other axes. Any commit which descends from <commit> may be",
          t"named wherever a value is; `jiku axis value <axis> <commit>` makes one a value." )

    case t"sync" =>
      List
        ( t"jiku sync [<branch>…]",
          t"",
          t"On each axis which follows the git repository, takes up the tags which are new, and",
          t"keeps a value for what is not yet released on the current branch, or those named." )

    case t"checkout" =>
      List
        ( t"jiku checkout <value>… [--indirect | --direct] [--force]",
          t"",
          t"Makes the working tree the documents at the values given; an axis which is not named",
          t"stays at its value. --indirect shows each document beside the one it derives from,",
          t"every line with a sigil; --direct shows it plain. Edits which are not checked in",
          t"prevent it, unless --force discards them." )

    case t"status" =>
      List
        ( t"jiku status [<value>…] [--all]",
          t"",
          t"Shows the edits which are not checked in, and at the point checked out the lines yet",
          t"to be translated and the passages which are stale, counting those edits. With values,",
          t"it reports on every point at or below them, as `jiku status fr`; with --all, on",
          t"every point. A point's work which the points above it share is counted, not listed." )

    case t"todo" =>
      List
        ( t"jiku todo [<value>…] [--checkout]",
          t"",
          t"Lists what is to be translated or checked at the points at or below the values given,",
          t"each piece of work at the earliest point which has it, where doing it does it for the",
          t"points below. --checkout checks out the first point listed, in the view which shows",
          t"its work: against the change which brought it, or else beside its reference." )

    case t"grid" =>
      List
        ( t"jiku grid [<axis> [<axis>]]",
          t"",
          t"Shows a cell for every pair of values of two axes, the first two unless they are",
          t"named, with the other axes at the values checked out. A cell gives how much is",
          t"translated, then the lines yet to be (?), the stale passages (!) and the hunks which",
          t"conflict or have no place (x), and is coloured by the worst of them." )

    case t"checkin" =>
      List
        ( t"jiku checkin [<path>…] [--only <axis> | --since <value> | --origin <axis>]",
          t"                [--remove] [--dry-run]",
          t"",
          t"Stores the edited documents at the point checked out, so that every point below it",
          t"follows. --only keeps the edit to the points with this point's value on an axis;",
          t"--since stores it at an earlier value; --origin stores each change where its lines",
          t"first appeared. It then says how the work at each point has changed. --dry-run",
          t"stores nothing, and names the points whose content would change.",
          t"",
          t"In an indirect view, translate a `? ` line by adding `+ ` lines beneath it; a `- `",
          t"line with no `+ ` line is left out; delete a passage's `! ` lines once it is right." )

    case t"confirm" =>
      List
        ( t"jiku confirm [<path>…]",
          t"",
          t"Marks the stale passages at the point checked out as right as they are." )

    case t"ref" =>
      List
        ( t"jiku ref --none | --parent | <from>[..<to>]",
          t"",
          t"Changes how the working tree shows each document, keeping the edits in it: alone, as",
          t"plain text; beside the document it derives from; or against the change to that from",
          t"an earlier value, where only what the change calls for is marked." )

    case t"update" =>
      List
        ( t"jiku update",
          t"",
          t"Brings the working tree up to a store which has changed beneath it, as after a pull,",
          t"carrying the edits which are not checked in onto the documents as they now are." )

    case t"diff" =>
      List
        ( t"jiku diff [<path>…]",
          t"",
          t"Shows the edits which are not checked in: the lines of the working tree which differ",
          t"from what was checked out, sigils and all in an indirect view." )

    case t"cat" =>
      List
        ( t"jiku cat <path> [<value>…]",
          t"",
          t"Prints a document as it is at a point, which is the point checked out moved to the",
          t"values given." )

    case t"export" =>
      List
        ( t"jiku export <directory> [<value>…] [--along <axis> [--changes]] [--strict]",
          t"",
          t"Writes the plain documents at a point beneath a directory. --strict refuses while",
          t"any of them has stale, conflicting or untranslated lines.",
          t"",
          t"With --along, the documents at every value of that axis are written, each value's",
          t"in a directory of its name, and how many of them want attention there is said.",
          t"With --changes, a value's directory has only the documents which differ from those",
          t"at its parent on the axis, and each document its parent has and it has not is",
          t"listed as removed; the root value's directory has them all." )

    case t"check" =>
      List
        ( t"jiku check",
          t"",
          t"Verifies everything the store holds." )

    case t"migrate" =>
      List
        ( t"jiku migrate",
          t"",
          t"Makes a store of format 1 one of format 2, in which the records of a point are in a",
          t"directory for each of its values, one within another, and no two axes have a value",
          t"of one name; and each change holds an imprint of the lines it replaces, and not",
          t"the lines. A store which is of format 2 already is left as it is." )

    case t"install" =>
      List
        ( t"jiku install",
          t"",
          t"Installs tab-completions for the shells it finds." )

    case t"restart" =>
      List
        ( t"jiku restart",
          t"",
          t"Stops the background process which runs every command, and which keeps the stores",
          t"it has read from one command to the next. The next command starts another, with",
          t"the options for Java which JIKU_JAVA_OPTIONS then has: -Xmx4g gives it a heap of",
          t"4 GB, where it would otherwise have a quarter of the machine's memory." )

    case t"upgrade" =>
      List
        ( t"jiku upgrade",
          t"",
          t"Downloads the newest release, if it is newer than this one, and checks it. It takes",
          t"the place of this executable when jiku next runs, if its signature is one which",
          t"this executable accepts." )

    case _ =>
      Nil

  private def usage(synopsis: Text)(using Stdio): UsageError.type =
    Err.println(t"jiku: ${Jiku.bolt(6, 2).label} usage: $synopsis")
    UsageError

  private type Raising[result] =
    (Tactic[Store.Error], Tactic[Workspace.Error], Tactic[Axis.Error]) ?=> result

  // Every command ends here: an error which the store, the axes or a check-in raises is
  // reported with its bolt code, and the command is refused.
  private def attempt(block: Raising[Refused.type | UsageError.type | Exit])(using Stdio)
  :   Refused.type | UsageError.type | Exit =

    def refuse(bolt: fulminate.Bolt, message: Text): Refused.type =
      Err.println(t"jiku: ${bolt.label} $message")
      Refused

    // The process's memory is watched while the command works, so that the command is told if
    // it runs out; and where the command itself is what finds it gone, its work is over when
    // that is caught here, and the store it was working in is no longer held by it.
    try
      Heap.attending(Err.println(_)):
        recover:
          case error: Store.Error     => refuse(error.bolt, Jiku.prose(error))
          case error: Workspace.Error => refuse(error.bolt, Jiku.prose(error))
          case error: Axis.Error      => refuse(error.bolt, Jiku.prose(error))

        . protect(block)

    catch case error: OutOfMemoryError => exhausted()

  // The directory the command was run in: the client's, not the daemon's.
  private def here(using cli: Cli): Text = cli.workingDirectory.directory()

  private def open()(using Cli): Workspace raises Store.Error raises Workspace.Error =
    Sourcing.viewing(Kept.open(Workspace.find(here)))

  // The point at the values given, from the point checked out, in the store which has them: a
  // commit of an axis's source which is not yet a value of it is made one, in memory.
  private def locate(store: Workspace, values: List[Text])
  :   Raising[(Workspace, Point)] =

    Sourcing.locate(store, Worktree.view(store), values)

  // A point as it is shown: the value on every axis.
  private def describe(store: Workspace, point: Point): Text =
    if store.space.axes.nil then t"the only point"
    else
      store.space.axes.map: axis => t"${axis.name}=${store.title(axis.name, point(axis))}"
      . join(t" ")

  private def documents(count: Int): Text =
    if count == 1 then t"1 document" else t"$count documents"

  private def init(operands: List[Text], live: Optional[Text])(using Cli, Stdio): Raising[Exit] =
    val tree = operands.head.or(if live.present then t".jiku/work/tree" else t"docs")
    val store = Workspace.init(here, tree, live)
    Disk.directory(store.tree)
    Out.println(t"Created a Jiku store in ${store.folder}; its working tree is $tree/")

    live.let: directory =>
      Out.println(t"Its live tree is $directory/; `jiku tag` stores what is written there.")

    Exit.Ok

  // The view of a document at a point is written to a file of the store's own, which an
  // editor is run on, on the terminal the command was given at; what it leaves is stored as a
  // check-in of that view. A file left by an edit which could not be stored is opened again,
  // as long as the store's document has not changed since.
  private def edit(path: Text, values: List[Text])
    ( using cli: Cli, stdio: Stdio, resident: Resident )
  :   Raising[Refused.type | Exit] =

    val (store, point) = locate(open(), values)
    val name = document(store, path)
    val rooted = store.space.storageAxis(point).absent
    val mode = if rooted then Worktree.Mode.Plain else Worktree.Mode.Beside
    val place = describe(store, point)

    Worktree.render(store, name, point, mode).lay(absent(path, place)): shown =>
      val folder = t"${store.work}/edit/${store.name(point)}"
      val file = t"$folder/$name"
      val copy = t"$folder/$name.shown"
      val kept = Disk.read(copy) == Store.text(shown) && Disk.exists(file)

      if !kept then
        Disk.write(file, Store.text(shown), store.staging)
        Disk.write(copy, Store.text(shown), store.staging)

      val editor =
        cli.environment.variable(t"VISUAL").or(cli.environment.variable(t"EDITOR")).or(t"vi")

      // The editor may be a command with arguments of its own, so a shell runs it.
      val status = resident.terminal(t"sh", List(t"-c", t"$editor \"$$1\"", t"sh", file), here)
      val edited = Disk.read(file).let(Store.lines(_)).or(shown)

      def discard(): Unit =
        Disk.remove(file, store.work)
        Disk.remove(copy, store.work)

      // The launcher answers 127 where it has no terminal to give the editor, as in a pipe.
      val ending =
        if status == 127 then t"could not be run, or there is no terminal to run it on"
        else t"ended with the status $status"

      if status != 0 then
        Err.println(t"jiku: the editor, $editor, $ending")
        Err.println(t"  nothing is stored; what it left is kept in $file")
        Refused
      else if edited == shown then
        discard()
        Out.println(t"At $place")
        Out.println(t"  nothing was changed in $name")
        Exit.Ok
      else
        Disk.locked(store.lock):
          val (fresh, point) = locate(open(), values)

          recover:
            case error: Workspace.Error =>
              Err.println(t"jiku: ${error.bolt.label} ${Jiku.prose(error)}")
              Err.println(t"  what was written is kept; `jiku edit` opens it again")
              Refused

          . protect:
              val tally = Worktree.amend(fresh, name, point, mode, shown, edited)
              tally.saved.let(Kept.hold(_))
              discard()
              Out.println(t"At $place")
              tallied(fresh, tally, false)
              Exit.Ok

  private def live(directory: Optional[Text])(using Cli, Stdio): Raising[Exit] =
    val store = open()

    def say(store: Workspace): Unit =
      val none = t"The store has no live tree; `jiku live <directory>` names one."

      Out.println:
        store.live.lay(none): (directory, point) =>
          t"The live tree is $directory, at ${describe(store, point)}"

    directory.lay(say(store)): directory =>
      Disk.locked(store.lock)(say(Live.settle(store, directory)))

    Exit.Ok

  private def working(axis: Text, value: Text)(using Cli, Stdio): Raising[Exit] =
    val store = open()

    Disk.locked(store.lock):
      val marked = Live.working(store, axis, value)
      val title = marked.title(axis, marked.named(axis, value).or(value))
      Out.println(t"The working value is $title, on the axis $axis")

      if marked.live.absent
      then Out.println(t"The store has no live tree; `jiku live <directory>` names one.")

      Exit.Ok

  private def addAxis
    ( axis:    Text,
      value:   Text,
      kind:    Text,
      pattern: Optional[Text],
      source:  Optional[SourceEntry] = Unset )
    ( using Cli, Stdio )
  :   Raising[Exit] =

    val store = open()

    Disk.locked(store.lock):
      val added = store.axis(axis, value, kind, pattern, source)
      val root = added.space.axes.filter(_.name == axis).head.let(_.root).or(value)
      Out.println(t"Added the axis $axis, whose root is ${added.title(axis, root)}")
      if kind == t"git" then Out.println(t"Run `jiku sync` to take up the repository's tags.")
      Exit.Ok

  // Every axis which follows the repository takes up its new tags; `branches` are tracked.
  private def sync(branches: List[Text])(using Cli, Stdio): Raising[Exit] =
    val store = open()

    Disk.locked(store.lock):
      val axes = store.settings.axis.filter(_.kind == t"git").map(_.name)

      axes.fold(store): (store, axis) =>
        // An axis with a source follows the tags of the source's repository.
        val sourced = store.entry(axis).let(_.source.present).or(false)
        val repository = if sourced then store.upstream.let(_.name).or(store.root) else store.root

        Sync.reading(repository): refs =>
          val (synced, notes) = Sync(store, axis, refs, branches)

          notes.each: note => Out.println(t"  $axis: $note")

          if notes.nil then Out.println(t"  $axis: nothing new")
          synced

      val advice = t"add one with `jiku axis add <axis> <root> --git`"
      if axes.nil then Out.println(t"No axis follows the repository; $advice.")
      Exit.Ok

  private def addValue(axis: Text, value: Text, parent: Optional[Text])(using Cli, Stdio)
  :   Raising[Exit] =

    val store = open()

    val git = store.entry(axis).let(_.kind == t"git").or(false)

    Disk.locked(store.lock):
      // On an axis which follows the repository, a value with a parent is a tag.
      val sourced = store.entry(axis).let(_.source.present).or(false)

      val updated = parent.lay(store.value(axis, value, parent)): above =>
        if sourced then store.value(axis, value, Unset)
        else if git then Sync.reading(store.root)(Sync.pin(store, axis, value, above, _))
        else store.value(axis, value, parent)

      // On an axis with a source the value is a commit, named by the start of its hash.
      val made = updated.entry(axis).lay(Nil)(_.value.map(_.name)).filter: name =>
        store.named(axis, name).absent

      val name = updated.named(axis, value).or(made.head).or(value)
      val found = updated.space.axes.filter(_.name == axis).head
      val above = found.let(_.value(name).parent).let(updated.title(axis, _)).or(t"")
      val translation = found.let(_.value(name).translation).or(false)
      val edge = if translation then t"a translation" else t"a variation"
      Out.println(t"Added the value $value to the axis $axis, as $edge of $above")
      Exit.Ok

  private def axes()(using Cli, Stdio): Raising[Exit] =
    val store = open()

    store.settings.axis.each: entry =>
      Out.println(t"${entry.name} (${entry.kind}, prefers ${entry.prefer})")

      store.space.axes.filter(_.name == entry.name).each: axis =>
        def show(value: Text, depth: Int): Unit =
          val indent = List.range(0, depth).map { level => t"  " }.join
          val detail = entry.value.filter(_.name == value).head
          val labels = detail.lay(Nil)(_.labels)
          val branch = detail.let(_.branch).or(false)

          val note =
            if axis.value(value).translation then t"  (translation)"
            else if branch then t"  (unreleased)"
            else if labels.nil then t""
            else t"  ${labels.join(t", ")}"

          Out.println(t"$indent$value$note")
          axis.children(value).each(show(_, depth + 1))

        show(axis.root, 1)

    if store.settings.axis.nil
    then Out.println(t"There are no axes; add one with `jiku axis add`.")

    Exit.Ok

  private def check()(using Cli, Stdio, Monitor): Raising[Refused.type | Exit] =
    val store = Workspace.inspect(Workspace.find(here))
    val faults = store.survey()

    faults.each: fault => Err.println(t"jiku: ${fault.bolt.label} ${Jiku.prose(fault)}")

    if faults.nil then
      val points = store.space.points.size
      Out.println(t"The store is sound: ${documents(store.documents.size)} over $points points")
      Exit.Ok
    else
      Refused

  private def migrate()(using Cli, Stdio): Raising[Exit] =
    val root = Workspace.find(here)

    Migration(root).lay(Out.println(t"The store is of format ${Settings.format} already")):
      count =>
        val points = if count == 1 then t"1 point" else t"$count points"
        val format = Settings.format
        Out.println(t"Made the store one of format $format: moved the records of $points")

    Exit.Ok

  private def cat(path: Text, values: List[Text])(using Cli, Stdio): Raising[Refused.type | Exit] =
    val (store, point) = locate(open(), values)

    store.content(document(store, path), point).lay(absent(path, describe(store, point))):
      lines =>
        Out.print(Store.text(lines))
        Exit.Ok

  private def absent(path: Text, place: Text)(using Stdio): Refused.type =
    Err.println(t"jiku: ${Jiku.bolt(4, 6).label} there is no document $path at $place")
    Refused

  // The document a path names: a path within the working tree, relative to the directory the
  // command was run in, or else relative to the working tree.
  private def document(store: Workspace, path: Text)(using Cli): Text =
    val full = if path.starts(t"/") then path else t"$here/$path"
    val prefix = t"${store.tree}/"
    if full.starts(prefix) then full.skip(prefix.length) else path

  // The mode of the view stays as it is unless one is asked for.
  private def checkout(values: List[Text], force: Boolean, indirect: Boolean, direct: Boolean)
    ( using Cli, Stdio, Monitor )
  :   Raising[Exit] =

    val store = open()

    if values.nil && !force && !indirect && !direct then
      val point = Worktree.view(store)
      Out.println(t"At ${describe(store, point)}${shown(store, Worktree.mode(store))}")
      val hint = t"`jiku axis` lists them"
      Out.println(t"Name the values to check out, as in `jiku checkout <value>…`; $hint.")
      Exit.Ok

    else
      Disk.locked(store.lock):
        val (located, point) = locate(store, values)

        val mode =
          if direct then Worktree.Mode.Plain else if indirect then Worktree.Mode.Beside
          else Worktree.mode(store) match
            // A view against a change is of one point; another point is shown beside its parent.
            case Worktree.Mode.Against(_, _) if !values.nil => Worktree.Mode.Beside
            case mode                                       => mode

        located.prepare(List(point))
        val count = Worktree.checkout(located, point, force, mode)
        val place = t"${describe(located, point)}${shown(located, mode)}"
        Out.println(t"Checked out ${documents(count)} at $place")
        Exit.Ok

  private def shown(store: Workspace, mode: Worktree.Mode): Text = mode match
    case Worktree.Mode.Plain  => t""
    case Worktree.Mode.Beside => t", as indirect views"

    case Worktree.Mode.Against(axis, value) =>
      t", as views against the change from ${store.title(axis, value)} on the axis $axis"

  // `change` is `<from>` or `<from>..<to>`, where `<to>`, if it is given, is the value checked
  // out.
  private def refer(change: Optional[Text], parent: Boolean)(using Cli, Stdio): Raising[Exit] =
    val store = open()

    Disk.locked(store.lock):
      val point = Worktree.view(store)

      val mode = change.lay(if parent then Worktree.Mode.Beside else Worktree.Mode.Plain): change =>
        val from = change.cut(t"..").head
        val to = change.skip(from.length + 2)
        val start = store.locate(point, List(from))
        val axis = store.space.axes.filter { axis => start(axis) != point(axis) }.head

        axis.lay(abort(Workspace.Error(Workspace.Reason.Unmoved(from)))): axis =>
          if to != t"" && store.locate(point, List(to)) != point
          then abort(Workspace.Error(Workspace.Reason.Against(axis.name, from)))

          Worktree.Mode.Against(axis.name, start(axis))

      val count = Worktree.refer(store, mode)
      Out.println(t"Showing ${documents(count)} at ${describe(store, point)}${shown(store, mode)}")
      Exit.Ok

  private def update()(using Cli, Stdio): Raising[Exit] =
    val store = open()

    Disk.locked(store.lock):
      val written = Worktree.update(store)

      written.each: document => Out.println(t"  updated  $document")

      if written.nil then Out.println(t"  the working tree is up to date")
      Exit.Ok

  private def diff(paths: List[Text])(using Cli, Stdio): Raising[Exit] =
    val store = open()

    Worktree.differences(store, paths.map(document(store, _))).each: (change, lines) =>
      Out.println(t"${label(change.kind)}  ${change.document}")
      lines.each: line => Out.println(t"  $line")

    Exit.Ok

  // Ethereal installs shell completions from the launcher it already knows about.
  private def install()(using Stdio, Resident, Diagnostics, Cli): Exit =
    import workingDirectories.javaBaseWorkingDirectory
    import environments.daemonClientEnvironment
    import logging.silentLogging
    given Entrypoint = scala.caps.unsafe.unsafeAssumePure(summon[Resident])

    Out.println(t"Installed tab-completions at:")
    Completions.ensure(force = true).each(Out.println(_))
    Exit.Ok

  private def prefer(axis: Text, parent: Boolean)(using Cli, Stdio): Raising[Exit] =
    val store = open()

    Disk.locked(store.lock):
      store.prefer(axis, parent)
      val shown = if parent then t"its storage parent's lines" else t"its own lines"
      Out.println(t"A stale hunk on the axis $axis shows $shown")
      Exit.Ok

  private def confirm(paths: List[Text])(using Cli, Stdio): Raising[Exit] =
    val store = open()

    Disk.locked(store.lock):
      val found = Worktree.confirm(store, paths.map(document(store, _)))

      found.each: (document, count) =>
        val passages = if count == 1 then t"1 stale passage" else t"$count stale passages"
        Out.println(t"  confirmed  $document  ($passages)")

      if found.nil then Out.println(t"  nothing is stale")
      Exit.Ok

  private val exportSynopsis: Text =
    t"jiku export <directory> [<value>…] [--along <axis> [--changes]] [--strict]"

  // With `along`, the documents at every value of that axis, the other axes as at the point,
  // each value's in a directory of its name: each document is derived once for them all, so
  // what a value inherits is not derived again for each value which inherits it. With
  // `changes` as well, only the documents which differ from those at the value's parent are
  // written. What an export derives is not kept: it is of every document, and a store which is
  // asked for one value after another would come to hold them all.
  private def publish
    ( directory: Text,
      values:    List[Text],
      strict:    Boolean,
      along:     Optional[Text] = Unset,
      changes:   Boolean        = false )
    ( using Cli, Stdio, Monitor )
  :   Raising[Exit] =

    val (store, point) = locate(open(), values)
    val target = if directory.starts(t"/") then directory else t"$here/$directory"

    along.lay:
      val count = Worktree.publish(store, point, target, strict)
      Out.println(t"Exported ${documents(count)} at ${describe(store, point)} to $directory")

    . apply: name =>
        Worktree.publish(store, point, name, target, strict, changes).each: published =>
          val folder = t"$directory/${Store.folded(published.value)}"

          if changes then published.removed.each: document =>
            Out.println(t"  removed  ${published.value}  $document")

          val wanting =
            if published.wanting == 0 then t""
            else if published.wanting == 1 then t"; 1 document wants attention there"
            else t"; ${published.wanting} documents want attention there"

          val count = documents(published.count)
          Out.println(t"Exported $count at ${published.value} to $folder$wanting")

    Exit.Ok

  private def label(kind: Worktree.Kind): Text = kind match
    case Worktree.Kind.Added    => t"added   "
    case Worktree.Kind.Modified => t"modified"
    case Worktree.Kind.Missing  => t"missing "

  // The lines of the content which a hunk in place gives, counted from one.
  private def span(placement: Placement): Text =
    if placement.to <= placement.from then t"${placement.from + 1}"
    else if placement.to == placement.from + 1 then t"${placement.from + 1}"
    else t"${placement.from + 1}-${placement.to}"

  private def lines(count: Int): Text = if count == 1 then t"1 line" else t"$count lines"

  private def passages(count: Int): Text =
    if count == 1 then t"1 stale passage" else t"$count stale passages"

  private def progress(sum: Survey.Sum): Text =
    t"${sum.done} of ${lines(sum.total)} translated (${sum.percent}%)"

  // What wants doing in the documents at a point, a line for each piece of it. A stale passage
  // is given by its line in the working tree, if the point is the one checked out, and
  // otherwise by its line in the plain document.
  private def report(store: Workspace, point: Point, works: List[Survey.Work], here: Boolean)
    ( using Stdio )
  :   Raising[Unit] =

    val liner: Optional[(Text, Placement) => Int] = if here then Worktree.liner(store) else Unset

    works.each: work =>
      val document = work.document

      if !work.pending.nil
      then Out.println(t"  pending   $document (${lines(work.pending.size)} to translate)")

      work.stale.each: placement =>
        val line = liner.lay(placement.from + 1)(_(document, placement))
        Out.println(t"  stale     $document:$line")

      store.dossier(document).issues(point).each:
        case Issue.Stale(_) =>
          ()

        case Issue.Conflict(shown, hidden) =>
          val origins = t"${store.name(shown.origin)} over ${store.name(hidden.origin)}"
          Out.println(t"  conflict  $document:${span(shown)} ($origins)")

        case Issue.Orphan(origin, _) =>
          Out.println(t"  orphan    $document (a hunk of ${store.name(origin)})")

        case Issue.Ambiguous(origin, _) =>
          Out.println(t"  ambiguous $document (a hunk of ${store.name(origin)})")

        case Issue.Overlay(origin) =>
          val record = t"the record of ${store.name(origin)} gives it whole"
          Out.println(t"  overlaid  $document (the source has it, and $record)")

        case Issue.Baseless(origin) =>
          val hunks = t"the hunks of ${store.name(origin)}"
          Out.println(t"  baseless  $document (the source has none for $hunks)")

  // With no values and without `all`, the point checked out; otherwise every point at or below
  // the values. The edits which are not checked in are counted as if they were.
  private def status(terms: List[Text], all: Boolean)(using Cli, Stdio, Monitor): Raising[Exit] =
    val (store, values) = Sourcing.admitting(open(), terms)
    val target = Worktree.view(store)
    Out.println(t"At ${describe(store, target)}${shown(store, Worktree.mode(store))}")
    val changes = Worktree.changes(store)

    changes.each: change => Out.println(t"  ${label(change.kind)}  ${change.document}")

    if changes.nil then Out.println(t"  nothing to check in")
    val written = Live.changes(store)

    // The live tree's edits are those of another point, and are counted with the rest.
    store.live.let: (directory, point) =>
      if !written.nil then
        val place = describe(store, point)
        Out.println(t"In the live tree, at $place, which `jiku tag` stores:")
        written.each: change => Out.println(t"  ${label(change.kind)}  ${change.document}")

    val (edited, unready) = Worktree.prospect(store)
    val (seen, unstored) = Live.prospect(edited)
    val failed = unready + unstored

    failed.each: document =>
      val reason = t"`jiku checkin --dry-run` says why it cannot be checked in"
      Out.println(t"  unready   $document ($reason)")

    val pending = !changes.nil || !written.nil
    val counted = if !pending then t"" else t", counting the edits not checked in"
    seen.prepare(if !all && values.nil then List(target) else seen.within(values))

    if !all && values.nil then
      report(seen, target, seen.documents.map(Survey.work(seen, _, target)), true)
      val sum = Survey.sum(seen, target)
      if sum.total > 0 then Out.println(t"  ${progress(sum)}$counted")
    else
      if pending then Out.println(t"  (what follows counts the edits not checked in)")

      seen.within(values).each: point =>
        val sum = Survey.sum(seen, point)

        if sum.total > 0 || sum.wanting then
          val state = if sum.total > 0 then progress(sum) else t"not a translation"
          Out.println(t"${describe(store, point)}: $state")
          val own = seen.documents.map(Survey.own(seen, _, point))
          report(seen, point, own, point == target)
          val mine = Survey.sum(own)

          val more = sum.pending - mine.pending

          val shared =
            (if more > 0 then List(t"${lines(more)} to translate") else Nil) +
              (if sum.stale > mine.stale then List(passages(sum.stale - mine.stale)) else Nil)

          val above = t"to be seen to at the points above"
          if !shared.nil then Out.println(t"  shared    ${shared.join(t" and ")}, $above")

    Exit.Ok

  private def wants(work: Survey.Work): Text =
    val pending = t"${lines(work.pending.size)} to translate"
    val faults = t"${work.faults} hunks in conflict or out of place"

    ( (if work.pending.nil then Nil else List(pending)) +
      (if work.stale.nil then Nil else List(passages(work.stale.size))) +
      (if work.faults == 0 then Nil else List(faults)) )

    . join(t", ")

  // The points at or below the values which have work of their own, each with that work.
  private def agenda(store: Workspace, values: List[Text])
  :   Raising[List[(Point, List[Survey.Work])]] =

    store.within(values).bind: point =>
      val works = store.documents.map(Survey.own(store, _, point)).filter(_.wanting)
      if works.nil then Nil else List((point, works))

  private def todo(terms: List[Text], take: Boolean)(using Cli, Stdio, Monitor): Raising[Exit] =
    val (store, values) = Sourcing.admitting(open(), terms)

    if take then Disk.locked(store.lock):
      agenda(store, values).head.lay(Out.println(t"Nothing wants doing.")): (point, works) =>
        val mode = Worktree.approach(store, point)
        val count = Worktree.checkout(store, point, false, mode)
        val place = t"${describe(store, point)}${shown(store, mode)}"
        Out.println(t"Checked out ${documents(count)} at $place")
        report(store, point, works, true)

        if mode != Worktree.Mode.Plain then
          Out.println(t"Translate a `? ` line by adding `+ ` lines beneath it. Once a passage with")
          Out.println(t"`! ` lines is right, delete those lines. Then `jiku checkin`, and")
          Out.println(t"`jiku todo` for what is left.")

      Exit.Ok

    else
      val (seen, _) = Worktree.prospect(store)
      seen.prepare(seen.within(values))
      val found = agenda(seen, values)

      found.each: (point, works) =>
        Out.println(describe(store, point))

        works.each: work =>
          val reach = Worktree.reach(seen, work.document, point)

          val below =
            if reach == 0 then t""
            else if reach == 1 then t"; and so at 1 point below"
            else t"; and so at $reach points below"

          Out.println(t"  ${work.document}: ${wants(work)}$below")

      found.head.lay(Out.println(t"Nothing wants doing.")): (point, works) =>
        val command = (t"jiku todo" :: values).join(t" ")
        val mode = Worktree.approach(seen, point)
        val place = t"${describe(store, point)}${shown(store, mode)}"
        Out.println(t"`$command --checkout` checks out $place")

      Exit.Ok

  // An axis's values, each after its parent, with how deep it is.
  private def tree(axis: Axis): List[(Text, Int)] =
    def recur(value: Text, depth: Int): List[(Text, Int)] =
      (value, depth) :: axis.children(value).bind(recur(_, depth + 1))

    recur(axis.root, 0)

  private def pad(text: Text, width: Int): Text =
    t"$text${List.range(text.length, width).map { index => t" " }.join}"

  private val Done = Chroma(46, 125, 50)
  private val Checking = Chroma(249, 200, 40)
  private val Partial = Chroma(239, 125, 20)
  private val Untouched = Chroma(198, 40, 40)
  private val Faulty = Chroma(142, 36, 170)
  private val Dark = Chroma(0, 0, 0)
  private val Light = Chroma(255, 255, 255)

  private def paint(text: Text, colour: Chroma): Teletype =
    val ink = if colour == Checking || colour == Partial then Dark else Light
    e"${Bg(colour)}(${Fg(ink)}($text))"

  // A cell for each pair of values of two axes, the other axes being at the values checked
  // out: how much of the point is translated, and what wants doing there.
  private def grid(names: List[Text])(using Cli, Stdio): Raising[UsageError.type | Exit] =
    val store = open()
    val target = Worktree.view(store)
    val (seen, _) = Worktree.prospect(store)
    val axes = store.space.axes
    val chosen = names.map: name => axes.filter(_.name == name).head

    val pair: Optional[(Axis, Optional[Axis])] = chosen match
      case Nil                                  => axes.head.let((_, axes.excerpt(1, 2).head))
      case (row: Axis) :: Nil                   => (row, Unset)
      case (row: Axis) :: (column: Axis) :: Nil => (row, column)
      case _                                    => Unset

    val synopsis = t"jiku grid [<axis> [<axis>]], each an axis which `jiku axis` lists"

    pair.lay(usage(synopsis)):
      (rows, columns) =>
        val across: List[Optional[Text]] =
          columns.lay(List[Optional[Text]](Unset))(tree(_).map(_(0)))

        def title(axis: Optional[Axis], value: Optional[Text]): Text =
          axis.let { axis => value.let(store.title(axis.name, _)) }.or(t"")

        def at(row: Text, column: Optional[Text]): Point =
          val moved = target.move(rows, row)
          columns.let { axis => column.let(moved.move(axis, _)) }.or(moved)

        def content(sum: Survey.Sum): Text =
          if sum.total == 0 && !sum.wanting then t"·" else
            ( List(if sum.total == 0 then t"-" else t"${sum.percent}%") +
              (if sum.pending > 0 then List(t"${sum.pending}?") else Nil) +
              (if sum.stale > 0 then List(t"${sum.stale}!") else Nil) +
              (if sum.faults > 0 then List(t"${sum.faults}x") else Nil) )

            . join(t" ")

        def colour(sum: Survey.Sum): Optional[Chroma] =
          if sum.faults > 0 then Faulty
          else if sum.pending > 0 then (if sum.done == 0 then Untouched else Partial)
          else if sum.stale > 0 then Checking
          else if sum.total > 0 then Done
          else Unset

        val body: List[(Text, List[Survey.Sum])] = tree(rows).map: (row, depth) =>
          val indent = List.range(0, depth).map { level => t"  " }.join
          val sums = across.map: column => Survey.sum(seen, at(row, column))
          (t"$indent${store.title(rows.name, row)}", sums)

        val heads = across.map(title(columns, _))

        val wide =
          (heads.map(_.length) + body.bind(_(1).map(content(_).length))).fold(4)(_.max(_)) + 2

        val margin = body.map(_(0).length).fold(rows.name.length)(_.max(_)) + 2

        val fixed =
          axes.filter { axis => axis != rows && columns.lay(true)(_ != axis) }.map: axis =>
            t"${axis.name}=${store.title(axis.name, target(axis))}"

        val over = columns.lay(t""): axis => t" by ${axis.name}"
        val place = if fixed.nil then t"" else t", at ${fixed.join(t" ")}"
        Out.println(t"Lines translated, ${rows.name}$over$place")
        Out.println(t"")
        Out.println(t"${pad(t"", margin)}${heads.map { head => pad(t" $head", wide) }.join(t" ")}")

        body.each: (label, sums) =>
          val cells: List[Teletype] = sums.map: sum =>
            val text = pad(t" ${content(sum)}", wide)
            colour(sum).lay(e"$text")(paint(text, _))

          Out.println(e"${pad(label, margin)}${cells.join(e" ")}")

        Out.println(t"")

        Out.println:
          List
            ( paint(t" done ", Done), paint(t" stale passages (!) ", Checking),
              paint(t" partly translated (?) ", Partial), paint(t" not begun ", Untouched),
              paint(t" conflicts (x) ", Faulty) )

          . join(e" ")

        Exit.Ok

  private def checkin(paths: List[Text], remove: Boolean, dry: Boolean, reach: Worktree.Reach)
    ( using Cli, Stdio )
  :   Raising[Exit] =

    // The value which `--since` names may be a revision of the source which is not yet a value.
    val (store, since) = reach match
      case Worktree.Reach.Since(value) =>
        val (store, named) = Sourcing.admitting(open(), List(value))
        (store, named.head.let(Worktree.Reach.Since(_)).or(reach))

      case _ =>
        (open(), reach)

    Disk.locked(store.lock):
      val tally = Worktree.checkin(store, paths.map(document(store, _)), remove, dry, since)
      tally.saved.let(Kept.hold(_))
      tallied(store, tally, dry)
      if tally.stored.nil && tally.skipped.nil then Out.println(t"  nothing to check in")
      Exit.Ok

  // Stores the live tree and, if a name is given, releases the working value as it.
  private def tag(name: Optional[Text], remove: Boolean, dry: Boolean)(using Cli, Stdio)
  :   Raising[Refused.type | Exit] =

    val store = open()

    Disk.locked(store.lock):
      val (directory, point) =
        store.live.or(abort(Workspace.Error(Workspace.Reason.Lifeless)))

      // A release which would be refused is refused before anything is stored.
      name.let(Live.releasing(store, _))
      val tally = Live.store(store, Nil, remove, dry)
      tally.saved.let(Kept.hold(_))
      Out.println(t"At ${describe(store, point)}")
      tallied(store, tally, dry)

      if tally.stored.nil && tally.skipped.nil
      then Out.println(t"  nothing to store: the live tree is as the store has it")

      name.let: name =>
        val (entry, value) = Live.releasing(store, name)

        // A release is of the whole tree: it is not made while a document is passed over.
        if !tally.skipped.nil then
          Out.println(t"  not released: --remove deletes the documents which are missing")
        else if dry then
          Out.println(t"  would release ${value.name} as $name")
        else
          val released = Live.release(tally.saved.or(store), name)
          Kept.hold(released)
          val begun = t"${value.name} begins again beneath it"
          Out.println(t"  released ${value.name} as $name on the axis ${entry.name}; $begun")

      if name.present && !tally.skipped.nil then Refused else Exit.Ok

  // What a check-in stored, and what it did to the work at each point.
  private def tallied(store: Workspace, tally: Worktree.Tally, dry: Boolean)(using Stdio)
  :   Raising[Unit] =

    val verb = if dry then t"would store" else t"stored"

    tally.stored.each: change => Out.println(t"  $verb  ${label(change.kind)}  ${change.document}")

    tally.skipped.each: change =>
      Out.println(t"  skipped  ${change.document} is missing; --remove deletes it at this point")

    if dry then
      val changed = tally.effects.filter(_.changed).map: effect => describe(store, effect.point)

      val named = if changed.size <= 4 then changed.join(t", ") else
        t"${changed.keep(3).join(t", ")} and ${changed.size - 3} others"

      val points = if changed.size == 1 then t"1 point" else t"${changed.size} points"
      if !changed.nil then Out.println(t"  would change the content at $points: $named")

    // What the check-in does to the work at each point.
    tally.effects.each: effect =>
      def more(count: Int, one: Text, many: Text): List[Text] =
        val size = if count < 0 then 0 - count else count
        val noun = if size == 1 then one else many
        val change = if count > 0 then t"more" else t"fewer"
        if count == 0 then Nil else List(t"$size $change $noun")

      val parts =
        more(effect.pending, t"line to translate", t"lines to translate") +
          more(effect.stale, t"stale passage", t"stale passages")

      val verb = if dry then t"would leave" else t"leaves"
      val place = describe(store, effect.point)
      if !parts.nil then Out.println(t"  $verb  $place with ${parts.join(t", ")}")
