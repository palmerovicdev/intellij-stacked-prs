import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel
import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import kotlin.text.isNotBlank

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.intellij.platform")
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

// El toolchain es el JBR 25 de la IDEA instalada (org.gradle.java.installations.paths
// en gradle.properties). Bytecode 21: corre igual sobre el JBR 25 de la 2026.2.
kotlin {
    jvmToolchain(25)
    compilerOptions {
        jvmTarget = JvmTarget.JVM_21
        // Sin puentes hacia los metodos por defecto de las interfaces de la plataforma:
        // en el modo por defecto Kotlin sobrescribe en cada clase todos los metodos por
        // defecto (tambien los deprecados), y el Plugin Verifier los cuenta como usos.
        jvmDefault = JvmDefaultMode.NO_COMPATIBILITY
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 21
}

// null -> camino de CI, que descarga platformVersion (la misma version que la
// instalada). No-null -> todo contra el IDE ya instalado.
val localIde: String? = providers.gradleProperty("localIdePath").orNull?.takeIf(String::isNotBlank)

// La rama (262, 263...) del IDE instalado, de su product-info.json; null en el camino de CI.
val localIdeBranch: Int? = localIde?.let { file("$it/Contents/Resources/product-info.json") }
    ?.takeIf { it.isFile }
    ?.let { Regex("\"buildNumber\"\\s*:\\s*\"(\\d+)").find(it.readText())?.groupValues?.get(1)?.toInt() }

dependencies {
    testImplementation("junit:junit:4.13.2")
    // El framework de pruebas de la plataforma lo pide en tiempo de ejecucion.
    testImplementation("org.opentest4j:opentest4j:1.3.0")

    intellijPlatform {
        // Los tests de flujo (StackService con un `gh` falso) corren dentro de una aplicacion
        // headless: son unas librerias, no otro IDE.
        // -PplatformLibsVersion=263.x fija unas ya descargadas: tras actualizar la IDEA, las de su
        // build pueden no estar en la cache y --offline falla.
        val platformLibsVersion = providers.gradleProperty("platformLibsVersion").orNull
        if (platformLibsVersion != null) {
            testFramework(TestFrameworkType.Platform, platformLibsVersion)
            javaCompiler(platformLibsVersion)
        } else testFramework(TestFrameworkType.Platform)
        // Obligatorio: la pila vive en un repositorio Git y el plugin la lee con git4idea.
        bundledPlugin("Git4Idea")
        // GitRepository y GitRepositoryManager exponen tipos de dvcs (Repository.State,
        // AbstractRepositoryManager, VcsRepositoryMappingListener), y esos modulos de la
        // plataforma no entran solos en el classpath.
        bundledModule("intellij.platform.vcs.dvcs")
        bundledModule("intellij.platform.vcs.dvcs.impl")
        // Desde 2026.3 (263) el VCS es un plugin incluido y parte de sus clases (Hash,
        // CommitContext) estan en modulos aparte; en 262 todo eso iba en el nucleo.
        if (localIdeBranch != null && localIdeBranch >= 263) {
            bundledPlugin("com.intellij.platform.vcs")
            bundledModule("intellij.platform.vcs.shared")
            bundledModule("intellij.platform.vcs.core")
        }

        // El plugin GitHub NO se compila: solo se referencian sus grupos de acciones por
        // id en upstack-github.xml. Ni una clase suya en el classpath -> imposible usar
        // por descuido su API interna.

        if (localIde != null) {
            local(localIde)
        } else {
            create(
                providers.gradleProperty("platformType"),
                providers.gradleProperty("platformVersion"),
            )
        }
    }
}

intellijPlatform {
    // Indexar las opciones de Settings arranca un IDE headless que, contra el IDE local,
    // choca con el sandbox de runIde. Solo en CI.
    buildSearchableOptions = localIde == null

    pluginConfiguration {
        id = providers.gradleProperty("pluginId")
        name = providers.gradleProperty("pluginName")
        version = providers.gradleProperty("pluginVersion")

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            // Sin cota superior: el nucleo solo usa API publica. La integracion con los menus
            // de Pull Requests se degrada sola (las acciones se ocultan) si cambia.
            untilBuild = provider { null }
        }

        changeNotes = provider {
            """
            <h3>0.30.0 &mdash; Ask GitHub for less, and one name for each thing</h3>
            <ul>
              <li><b>Opening a pull request or an issue again does not read it again:</b> nothing is asked if it was read a moment ago; otherwise, one short question, and the rest only if something changed.</li>
              <li><b>A page appears part by part,</b> as each one arrives, and <i>Changes</i> uses what the page has already read.</li>
              <li><b>Refresh keeps the pages</b> that <i>Load more</i> brought.</li>
              <li><b>Delete the lists kept on disk</b> in <i>Settings | Version Control | Upstack</i>, which says how much they take.</li>
              <li><b>Each action has one name,</b> and the checks have the same icons everywhere. <i>Open on GitHub</i> is in the page of a pull request too.</li>
              <li><b>An empty list says why</b> in its center, and the repository is only asked for when there are several.</li>
              <li><b>Show Layer Changes no longer holds the IDE</b> while git starts, and the settings say at once when a refresh is too frequent.</li>
            </ul>
            <h3>0.29.0 &mdash; Review only what is new</h3>
            <ul>
              <li><b>What changed since your review:</b> if a pull request has changes after you reviewed it, <i>Changes</i> says in how many files, and <i>See Only That</i> shows them against the version you reviewed. It works after a rebase too.</li>
              <li><b>Show Layer Changes opens in the same view as the changes of a pull request.</b> It is read with git, so a layer that is not published has it too, and it follows your commits.</li>
            </ul>
            <h3>0.28.0 &mdash; Everything else about issues</h3>
            <ul>
              <li><b>Several at once:</b> select them and change their status, people, labels, type, milestone or projects, or close them. If GitHub refuses some, the rest change and those stay selected, with the reason.</li>
              <li><b>The issue forms of your repository</b> are filled in here, and the text is the one GitHub would write.</li>
              <li><b>Projects:</b> which ones an issue is in, and its column. Add it, move it or take it out.</li>
              <li><b>Labels and milestones:</b> make, change and delete them, with how many issues use each one.</li>
              <li><b>More&hellip; in the page of an issue:</b> attach images and videos, see its artifacts and what each text said before, duplicate, pin, lock, transfer or delete it.</li>
              <li><b>A new issue from a comment,</b> and what an agent suggests, to accept or dismiss.</li>
              <li><b>Go to Issue&hellip;</b>, with Double Shift, opens one by its number or its words.</li>
            </ul>
            <h3>0.27.0 &mdash; How issues relate</h3>
            <ul>
              <li><b>Parent, sub-issues, blocked by, blocking and related:</b> tie and untie them beside the page of an issue, also across repositories. What GitHub would refuse, as a circle, is said before asking; and moving an issue that is part of another one asks first.</li>
              <li><b>Sub-issues:</b> write a new one from its parent, add one that exists, change their order or take them out.</li>
              <li><b>A stack from the sub-issues:</b> a layer for each one, in the order you choose, and each layer closes its own.</li>
              <li><b>Arrange the checks of a description:</b> add, move and delete them with what is under them, or make an issue or a sub-issue of one.</li>
            </ul>
            <h3>0.26.0 &mdash; From an issue to its stack, and back</h3>
            <ul>
              <li><b>Start Work&hellip;</b> makes the branch of an issue: a layer over your stack, a new stack or a loose branch, with its name proposed. The issue can go to <i>In progress</i> and be yours. <i>New Stack</i> and <i>Add Layer</i> can be for an issue too.</li>
              <li><b>The Work tab of an issue</b> has its branches and its pull requests, the ones of a stack together, and says which one closes it.</li>
              <li><b>Publish says what closes each issue:</b> the whole stack, one layer or nothing. It is written in the descriptions, and moved if you add layers on top later.</li>
              <li><b>Merging says which issues close and which stay open.</b> If GitHub leaves one open that should have closed, you can close it from the banner.</li>
              <li><b>Closing a stack</b> names the issues left without work, and can put them back to be done.</li>
              <li><b>Each layer and each pull request show the issues they close.</b> Link and unlink them from the page of the pull request.</li>
              <li><b>News of your issues:</b> answers, mentions, assignments, closings and what no longer blocks one. Only while you use the IDE, and you can turn it off.</li>
            </ul>
            <h3>0.25.0 &mdash; Write and organize issues</h3>
            <ul>
              <li><b>New Issue:</b> with the templates of your repository, its people, labels, type and milestone. The window does not block the code, keeps what you wrote if you close it, and stays until GitHub has it. <i>Create more</i> leaves it ready for the next one.</li>
              <li><b>Change everything beside the page where you read it:</b> status, assignees (coding agents too, where the repository has them), labels, type, milestone, the fields of your organization and your notifications. It shows at once, and goes back with the reason if GitHub refuses it.</li>
              <li><b>Close as duplicate,</b> finding the other issue by its words, its number or its address. It can be undone.</li>
              <li><b>Comments:</b> delete them, hide them with a reason, show them again, and pin one to the top of its issue. Hidden ones are folded, in pull requests too.</li>
              <li><b>Nobody's text is lost:</b> if somebody else changed it while you were editing, you are told before saving and can compare both.</li>
              <li>Reactions show as soon as you click them.</li>
            </ul>
            <h3>0.24.0 &mdash; Find any issue</h3>
            <ul>
              <li><b>The search completes itself,</b> with every filter GitHub has for issues and the values of your repository: labels with their color, people, milestones, types, statuses, projects, teams, fields, dates and other issues. Press Down to see them all, Tab to take one.</li>
              <li><b>The common filters are one click away,</b> and <i>More</i> has the rest. What you choose is written in the search, and what you write shows in the filters.</li>
              <li><b>Your own views:</b> save a search with a name, or copy it as a GitHub search.</li>
              <li><b>Groups</b> by status, type, assignee, milestone, parent issue or a field of your organization.</li>
              <li><b>A misspelled filter is named</b> instead of showing an empty list.</li>
              <li>Fixed: a search with <code>OR</code> brought issues of other repositories.</li>
            </ul>
            <h3>0.23.0 &mdash; Issues, in the IDE</h3>
            <ul>
              <li><b>A new Issues tab:</b> open and closed with their counts, views such as <i>Assigned to me</i> or <i>Without a pull request</i>, and a search that GitHub runs over all of them. Type <code>#12</code> and press Enter to go there.</li>
              <li><b>Each issue opens in its own editor tab,</b> as the pull requests: description, comments, the pull request that closes it, its sub-issues and what blocks it. Comment, edit, close or reopen it there.</li>
              <li><b>Tick the checks where you read them,</b> in issues and pull requests. Only that check changes, whatever others wrote meanwhile.</li>
              <li><b>Numbers and GitHub addresses open here,</b> with their title and state on hover.</li>
              <li><b>Comments, replies and resolving wait their turn</b> when something else is running, instead of being refused.</li>
            </ul>
            <h3>0.22.0 &mdash; The next step, always in sight</h3>
            <ul>
              <li><b>The big button of a pull request is what comes next:</b> mark it ready, see the failed check or the open threads, ask for a review or submit yours, update the branch, check it out or merge.</li>
              <li><b>Whatever is off says why</b>, in menus and buttons.</li>
              <li><b>A layer of the stack opens the page of its pull request</b>, with its checks, changes and threads. No more separate windows.</li>
              <li><b>Submit Review&hellip; no longer covers the code:</b> keep reading and commenting while it is open. Close it and your text is still there while the project is open.</li>
              <li><b>Waiting for my review</b> is a filter of the list, and the status, order and review filters are remembered.</li>
              <li>When the list fails or is empty, the way out is right there: try again, clear the filters or log in.</li>
              <li>One <i>Refresh</i> for the whole page, and everything you can click answers the keyboard and shows its focus.</li>
            </ul>
            <h3>0.21.0 &mdash; One way to do each thing</h3>
            <ul>
              <li><b>People, teams, milestones and labels are picked the same way:</b> search, move with the arrows and mark with Enter or Space. What is added and taken out is always shown before applying.</li>
              <li><b>Resolving says the same everywhere:</b> <i>Resolve</i>, <i>Unresolve</i> and, meanwhile, <i>Resolving…</i></li>
              <li>A change to a pull request reaches the list and its page at once, wherever it was made.</li>
              <li>Merging, editing labels and reading the stack of a pull request no longer wait for ever when GitHub does not answer.</li>
            </ul>
            <h3>0.20.0 &mdash; Review without leaving the code</h3>
            <ul>
              <li>Click a conversation in <b>Changes</b> to answer and resolve it right there. <b>Threads</b> takes replies too.</li>
              <li><b>Add to Review</b> keeps a comment under its line, seen only by you, until <b>Submit Review&hellip;</b> sends
                them all together. New commits move it with its lines, or it says they are gone.</li>
              <li>A <b>+</b> in the gutter comments on a line, or on the selected ones, wherever GitHub takes comments.
                <b>Suggest a change</b> starts from those lines.</li>
              <li><b>Next conversation</b> goes through the unresolved ones, file after file.</li>
              <li>Descriptions and comments are edited in their card, without a dialog.</li>
              <li>The files of the changes are read together, not one by one. The stack of a pull request shows at once when it
                was read before.</li>
              <li>Enter opens the selected pull request. In text boxes Tab moves on and Escape leaves, asking first if you wrote
                something.</li>
              <li>Fixed: a second file marked as viewed right after another could go back; resolving in <b>Threads</b> was slow to
                show in the other tabs; a push with the same number of lines left <b>Changes</b> in the old commit; selected
                rows spilled over what was beside them.</li>
            </ul>
            <h3>0.19.1 &mdash; The pull request list as soon as the project opens</h3>
            <ul>
              <li><b>Pull Requests</b> shows the last list while it reads GitHub, and says so until the new one arrives. It is
                kept in the system folder of the IDE, on your computer.</li>
              <li>The labels, people and milestones to choose from are read once every two minutes, not in each dialog.</li>
            </ul>
            <h3>0.19.0 &mdash; Less waiting, and fewer requests</h3>
            <ul>
              <li>An open pull request page asks one short question every 30 seconds, and reads the rest only when
                something changed (and every five minutes anyway).</li>
              <li>Nothing refreshes on its own while you are not looking: neither a hidden tab nor an IDE without the focus.
                It catches up when you come back.</li>
              <li>At most four reads at once from the pull request screens, and two that ask for the same share one.</li>
              <li>The pull request list stays as you left it, with what <b>Load more</b> brought and your selection.</li>
              <li>The stack and the data of its pull requests are read at the same time. Going back to a repository shows the
                stack it had while it is read again.</li>
              <li>The log of a finished job is read only once. Profile pictures are downloaded once for the whole IDE and kept
                for a week.</li>
            </ul>
            <h3>0.18.0 &mdash; A pull request page with its changes, checks and conversations</h3>
            <ul>
              <li><b>Tabs in the page of a pull request</b>, as on GitHub: <b>Overview</b>, <b>Changes</b>, <b>Checks</b>
                and <b>Threads</b>, each with its count. They used to be three separate windows.</li>
              <li><b>Changes, made again.</b> The files on top, with their state, their lines and a filter; under them,
                the diff in one or two columns, with the whole file or only what changes.</li>
              <li><b>Viewed</b> marks a file on GitHub and goes to the next one. They are the same marks as in the
                browser, and a file that changed since has a dot.</li>
              <li><b>Comment on lines</b> from the diff, and click a conversation under its line to open it in
                <b>Threads</b>.</li>
              <li>The changes are read sooner, and a file that was already seen is not read again.</li>
              <li>Branches created or deleted in the terminal are seen at once: a layer could go on without saying its
                branch was missing, and deleting a layer just made could leave its branch.</li>
            </ul>
            <h3>0.17.1 &mdash; The IDE no longer slows down while a pull request page is open</h3>
            <ul>
              <li><b>The whole IDE was slow while the tab of a pull request was open</b>, even if nobody touched it:
                painting its texts asked for a new layout, which painted them again, without end. Fixed.</li>
              <li><b>Closing the tab of a pull request and opening it again</b> shows at once what it had, and reads
                GitHub behind. It used to start from nothing.</li>
            </ul>
            <h3>0.17.0 &mdash; Re-run one job, stop a run, and stacks that stay tracked</h3>
            <ul>
              <li><b>Checks.</b> <b>Re-run this job</b> runs again only one, whether it failed or not
                (<code>gh run rerun --job</code>), and <b>Stop the run</b> cancels the jobs that have not ended
                (<code>gh run cancel</code>), after asking. While something of the run goes on, the options to re-run
                are off and say why.</li>
              <li><b>Renaming or deleting a layer, and publishing only one,</b> could stop halfway and leave the stack
                untracked when git could not carry uncommitted changes to another branch. Now that is tried before
                anything is touched.</li>
              <li><b>Publish says when GitHub kept the stack as it was.</b> <code>gh stack submit</code> can end well and
                say so only in its output.</li>
              <li><b>gh-stack 0.3.0</b> is a known version, and with a recent <code>gh</code> the plugin offers again to
                install the extension when it is missing.</li>
              <li>Reading the state of git no longer locks the index while you work in the terminal.</li>
            </ul>
            <h3>0.16.3 &mdash; Merge from the page of a pull request, and code owner approvals</h3>
            <ul>
              <li><b>Merge pull request</b> on the page of a pull request, with the same confirmation window as the menu of
                the list. It is off while something stops the merge, and its tooltip says what. It replaces
                <b>View Merge Status</b>.</li>
              <li><b>Code owners.</b> When the rules ask for the approval of a code owner but for no number of approvals,
                <b>Approvals</b> said <i>None required</i>. Now it says one is still required, and a shield marks who has
                to approve.</li>
              <li>The merge summary looks as on GitHub, and reviewers who only commented are listed apart.</li>
            </ul>
            <h3>0.16.2 &mdash; A page tab per pull request, and merge from the list</h3>
            <ul>
              <li><b>Merge from the list.</b> The right-click menu of a pull request card adds Merge
                (with auto-merge, or <code>gh stack merge</code> for a stack), Submit Review, Check Out
                Stack, Reviewers, Assignees and Close Pull Request, with Edit and Copy submenus.</li>
              <li><b>One editor tab per pull request.</b> Double-clicking a card opens the pull request
                page in an editor tab titled with its number (<code>#12</code>), not inside the Stacks
                window. Opening the same pull request again focuses its tab instead of duplicating it,
                and closing it stops its 30-second refresh.</li>
            </ul>
            <h3>0.16.1 &mdash; Works on 2026.2 again</h3>
            <ul>
              <li><b>IntelliJ IDEA 2026.2.</b> 0.16.0 failed there with <code>NoSuchMethodError</code> when
                running any stack operation, refreshing the pull requests or closing some dialogs.</li>
              <li>No more deprecated platform API.</li>
            </ul>
            <h3>0.16.0 &mdash; Every pull request of the repository, and its stack</h3>
            <ul>
              <li><b>Pull Requests tab.</b> The pull requests of the repository as cards: state, author,
                branch, review, checks, conflicts, size, labels and review conversations. Search, filter by
                status, author, label, assignee or review, sort by date, and <b>Load more</b>. It refreshes on
                its own while it is on screen.</li>
              <li><b>Go through a stack as on GitHub.</b> A pull request in a stack shows where it is
                (<i>1/4</i>). Click it to see every layer, from the top one down to the base branch, and check
                out any of them (<code>git checkout</code>, or <code>gh pr checkout</code> when its branch is
                not on your machine yet).</li>
              <li><b>A tab per pull request.</b> Double-click a card to see the pull request as on its GitHub
                page: what it needs to merge, checks, description, comments and conversations. Comment, reply,
                resolve, review or close it there. It refreshes every 30 seconds.</li>
              <li><b>Copy Review Comments&hellip;</b> The review conversations one by one, by file, with their
                code and rendered as on GitHub. Resolve or unresolve them, and copy one, a file's or the checked
                ones as Markdown, ready to paste into an assistant.</li>
              <li><b>Checks step by step.</b> The checks window lists the steps of each GitHub Actions job and
                opens the log of each one, with the errors of the failed step at the top. <b>Copy failure</b>
                copies them with their context.</li>
            </ul>
            <h3>0.15.12 &mdash; Pull request templates and a Markdown file per layer</h3>
            <ul>
              <li><b>Templates.</b> <b>Settings | Version Control | Upstack | Pull request templates</b>
                keeps a list of templates (name, title, description) you can add, edit and remove.
                <code>{branch}</code> becomes the layer's branch and <code>{commits}</code> what is
                proposed from its commits.</li>
              <li><b>Where a pull request is written.</b> <b>Publish as Draft…</b>, <b>Publish Ready for
                Review…</b> and, for each new layer, <b>Publish Stack…</b> let you write it in the dialog or
                in a Markdown file of the layer, <code>.upstack/&lt;branch&gt;.md</code> at the repository root
                (the first <code># Title</code> line is the title, the rest the description). With the file,
                what it says when you accept the dialog goes to GitHub with
                <code>gh pr edit --title … --body …</code>. <b>Open in Editor</b> closes the dialog (it is
                modal) and opens the file; publish again when it is ready.</li>
              <li><b>Apply a template, or start empty.</b> <b>Template:</b> offers <b>Empty</b> and your
                templates; <b>Apply Template</b> fills the fields or, when you edit in the file, rewrites it
                (it asks before replacing other text).</li>
              <li><b>Edit the title and the description of a pull request.</b> <b>Edit Title…</b> is now
                <b>Edit Title and Description…</b>: it reads the description
                (<code>gh pr view --json body</code>) and sends it with the title only if you changed it
                (<code>gh pr edit --title … --body …</code>). Same editor: fields or file, template or empty.</li>
            </ul>
            <h3>0.15.11 &mdash; The window refreshes on its own, as often as you choose</h3>
            <ul>
              <li>While the <b>Stack</b> tab of the <b>Stacks</b> window is on screen, the stack is read
                again every 60 seconds (<code>gh stack view --json</code> and the state of its pull
                requests with <code>gh api graphql</code>), so reviews, finished checks and changes made
                outside the IDE show up without pressing <b>Refresh</b>. Never while a command runs; it
                counts from the last read.</li>
              <li>Set the interval in <b>Settings | Version Control | Upstack | Refresh the stack every</b>:
                0 turns it off; otherwise at least 10 seconds.</li>
            </ul>
            <h3>0.15.10 &mdash; Add Layer no longer jumps to the top of the screen</h3>
            <ul>
              <li>Typing a branch that already exists in <b>Add Layer…</b> made the dialog flicker
                and jump to the top of the screen when its note appeared: before the width was laid
                out, the note was measured at a negative width and asked for thousands of pixels.
                It now asks for one line and the dialog grows downward, in place.</li>
            </ul>
            <h3>0.15.9 &mdash; The final-layer label your way, and before Merge Stack if you want</h3>
            <ul>
              <li><b>The label in Settings.</b> <i>Settings | Version Control | Upstack</i> has a
                <i>Final-layer label</i> group with its name, color (color picker or hex code) and
                description; the defaults are the usual ones (<code>stack-final</code>,
                <code>8250DF</code>). Each field says what it is for and the command that uses it.
                <b>Create It and Retry</b> creates the label with that color and description
                (<code>gh label create NAME --color RRGGBB --description TEXT --force</code>).</li>
              <li><b>Add it before Merge Stack (optional, off by default).</b> With the new checkbox
                on, when the top pull request being merged lacks the label, <b>Merge Stack…</b> and
                <b>Merge Up to Here…</b> first create or update the label, add it to that pull
                request and remove it from any other layer that has it, as <b>Mark as Final
                Layer</b> does, then merge. The merge dialog shows every command. If one fails,
                nothing is merged and the notification says why.</li>
            </ul>
            <h3>0.15.8 &mdash; The help of Close Stack… in the stack list</h3>
            <ul>
              <li>The help of <b>Close Stack…</b> on a row of the stack list showed the help of the
                Close dialog's <i>local</i> checkbox (both used the same text). It now says that it
                first checks out a layer only that stack has, then opens the usual dialog.</li>
              <li>After Push Stack, a stack read landing at the same moment can no longer mark the
                layers as waiting to be pushed again.</li>
            </ul>
            <h3>0.15.7 &mdash; The checks of a pull request: why they failed, re-run them, open them on GitHub</h3>
            <ul>
              <li><b>Checks window.</b> Click the <i>Checks</i> badge of a layer (or right-click the
                layer &rarr; <b>Checks&hellip;</b>) to see every check of its pull request with its
                state, who runs it (GitHub Actions or another app) and a summary. They are read when
                the window opens (<code>gh pr checks &lt;n&gt; --json &hellip;</code>), not on every
                refresh; <b>Refresh</b> reads them again.</li>
              <li><b>On each failed check</b>: <b>Why it failed</b> shows in the window the last lines
                of the log of the failed steps (<code>gh run view &lt;run&gt; --log-failed</code>),
                without timestamps or colours and only for that check's job; <b>Re-run</b> runs the
                failed jobs of that run again (<code>gh run rerun &lt;run&gt; --failed</code>) and
                reads the window and the stack again; <b>Open on GitHub</b> opens the check's page.</li>
              <li><b>Only GitHub Actions checks can be re-run from here.</b> Checks of other apps
                (Vercel, CircleCI&hellip;) can only be re-run by the app that created them: the window
                offers no Re-run and says so; Why it failed shows what that app publishes, and the full
                detail is on its page. If GitHub refuses the re-run (no write access to the
                repository), the window shows gh's error.</li>
              <li>One window per pull request, which does not block the IDE; the line at the bottom
                shows the last command.</li>
            </ul>
            <h3>0.15.6 &mdash; Banners up to date, never two that contradict each other</h3>
            <ul>
              <li><b>After a rebase, the Push Stack banner arrives as the needs-rebase banner
                goes.</b> It used to show as soon as the rebase finished, next to the rebase banner
                of the previous read, which took a moment to go. Now both change with the same read
                of the rebased stack. The notification with Push Stack still shows right away.</li>
              <li><b>The stopped-rebase banner goes as soon as Continue or Abort finish.</b> It used
                to stay until the next read and, meanwhile, turn yellow (unknown conflicts). And when
                a rebase stops, the earlier needs-rebase banner steps aside until the stopped-rebase
                banner shows.</li>
              <li><b>Git changes in the middle of an operation no longer re-read the stack</b>: it is
                read when the operation ends. A rebase or a push could show banners from an
                intermediate step.</li>
            </ul>
            <h3>0.15.5 &mdash; Close a stack from the list of stacks</h3>
            <ul>
              <li><b>Two stacks on the same base can be closed one by one.</b> On a branch that is
                the base of both (both on <code>main</code>), gh stack cannot tell which one to
                show or close, and nothing removed either of them. Now each stack with branches in
                the list has <b>Close Stack…</b> in its right-click menu: it checks out a layer
                that only that stack has, waits for it to load, and opens the usual Close Stack
                dialog for that stack alone. Cancel the dialog and you stay on that layer. When a
                stack has no local layer of its own, the option is disabled and says why.</li>
            </ul>
            <h3>0.15.4 &mdash; Forget several stacks at once</h3>
            <ul>
              <li><b>The list of stacks takes several at once</b> (Shift or Cmd/Ctrl-click). When
                every selected stack has lost its branches, the right-click menu offers
                <b>Forget N Stacks</b>: one confirmation listing them and one operation that
                forgets them one after another (<code>gh stack unstack --local</code> from a
                temporary branch of each, as when forgetting one). It is not offered if any of
                them still has branches. Recreate on Another Base… stays for one stack, and
                double-click and Enter still act on one row.</li>
            </ul>
            <h3>0.15.3 &mdash; Create Stack completes the layer names</h3>
            <ul>
              <li><b>The layers field of Create Stack… suggests the project's branches</b> as you
                type, like Add Layer: local and remote, matched by any word of the name, each one
                saying what it is. It completes the word you are typing, so it works for every
                layer of the list; layers of another active stack come last, greyed out.</li>
              <li><b>A branch only on the remote is adopted</b>: a local branch tracking it is
                created before <code>gh stack init</code>, and deleted if init fails. Before, init
                created another branch with that name from the base.</li>
            </ul>
            <h3>0.15.2 &mdash; Merge Stack always in view</h3>
            <ul>
              <li><b>Merge Stack…</b> and <b>Close Stack…</b> move to the start of the toolbar,
                right after Refresh. They used to be last and fell into the overflow (›) when the
                tool window was narrow.</li>
            </ul>
            <h3>0.15.1 &mdash; Add Layer notes no longer widen the dialog</h3>
            <ul>
              <li>The notes in <b>Add Layer…</b> (switching to the top layer first, a branch that
                already exists or is only on the remote, a top layer without commits) wrap to the
                dialog's width instead of stretching it to the length of the note.</li>
            </ul>
            <h3>0.15.0 &mdash; gh-stack 0.2.1 and repository link</h3>
            <ul>
              <li>Supports <b>gh-stack 0.2.1</b> and its shared stack catalog across Git worktrees,
                while continuing to support 0.1.1.</li>
              <li>When a stack rebase stops in another worktree, Upstack shows where to resolve and
                stage the conflicts before continuing.</li>
              <li>The plugin page now links to the public source repository.</li>
            </ul>
            <h3>0.14.0 &mdash; publish any layer</h3>
            <ul>
              <li><b>Publish any layer without a pull request</b> from its menu, not just the top one:
                <i>Publish as Draft&hellip;</i> and <i>Publish Ready for Review&hellip;</i> are no longer disabled
                when layers above it have no pull request. <code>gh stack submit</code> publishes them all, so the
                stack is tracked locally only up to that layer for the submit, and then whole again: the layers
                above stay without one. If it stops halfway, the stack is started again as it was. Not with
                merged or queued layers.</li>
              <li><b>Add Layer suggests every branch of the project</b>, local and remote, without asking: when
                the dialog opens and as you type, even with <i>Show suggestions as you type</i> turned off. Each one
                says what it is (<i>local</i>, its remote, <i>in this stack</i>, <i>in another stack</i>); the ones
                <code>gh stack add</code> does not take come last, greyed out, and the dialog says why. They are only
                suggestions: any other name works.</li>
              <li><b>A branch only on the remote is adopted</b>: a local branch tracking it is created first
                (<code>git branch --track</code>). Until now, typing its name created another branch from the top
                layer, and the next push would have overwritten the remote one.</li>
            </ul>
            <h3>0.13.0 &mdash; back to the list of stacks</h3>
            <ul>
              <li><b>Back to Stacks</b>, the arrow at the start of the Stacks toolbar: from a stack's layers to
                the list of local stacks, without changing branch. It works with a single stack too.</li>
              <li>On the trunk, the window no longer opens its only stack on its own: it lists the stacks, as it
                does when there are several. On a layer, its stack still opens.</li>
              <li>In the list, the stack of the current branch is marked <i>HEAD</i>: double-click it (or press
                Enter) to see its layers again, without a checkout.</li>
            </ul>
            <h3>0.12.3 &mdash; Add Layer suggests existing branches</h3>
            <ul>
              <li>The new layer's name autocompletes with the local branches gh-stack can adopt: every one
                except the trunk and the layers of this stack, and the layers of any other stack it tracks.
                An existing branch joins the stack as it is, without a rebase, and the dialog says so.</li>
            </ul>
            <h3>0.12.2 &mdash; a new name: Upstack</h3>
            <ul>
              <li>The plugin is now <b>Upstack</b> (<code>com.upstack</code>): its tool window, actions and
                settings page (Settings | Version Control | Upstack). Nothing changes in how it works.</li>
            </ul>
            <h3>0.12.1 &mdash; ready for the Marketplace</h3>
            <ul>
              <li>A complete description and release notes for this page. Nothing changes in how the plugin
                works.</li>
            </ul>
            <h3>0.12.0 &mdash; check the environment and log in</h3>
            <ul>
              <li><b>Check</b> in Settings | Version Control | Upstack: which <code>gh</code> is used and
                where, the account on each host, the <code>gh-stack</code> version, the repository's remotes and
                whether GitHub supports stacked pull requests there. It only reads, and every command goes to
                the Log.</li>
              <li>Whatever is missing has its fix next to it: <i>Install GitHub CLI</i>, <i>Install
                gh-stack</i>, <i>Upgrade gh-stack</i> and <i>Log In&hellip;</i>.</li>
              <li><b>Log In without a terminal</b>: <code>gh auth login --web</code> asks GitHub for a
                one-time code, and a dialog shows it, copies it and opens the page where it goes. The token
                stays with gh.</li>
              <li>Without a session, the Stacks window says so and offers to log in, instead of showing gh's
                error as is.</li>
              <li>A warning, once per version, if <code>gh-stack</code> is not v0.1.1, the version whose JSON
                and exit codes the plugin reads. It blocks nothing.</li>
            </ul>
            <h3>0.11.1 &mdash; the title of a new pull request</h3>
            <ul>
              <li>The proposed title of a new pull request is its branch name, in <i>Publish Stack&hellip;</i>
                and in a layer's <i>Publish</i>. The description still comes from its commits.</li>
            </ul>
            <h3>0.11.0 &mdash; layers without a branch, delete, rename and publish a layer</h3>
            <ul>
              <li>A layer whose branch is gone is marked <i>Branch deleted</i> (or <i>Only on origin</i>), and
                a banner explains that gh stack cannot rebase, sync or push without it.</li>
              <li><b>Restore Branch</b> recreates it from the remote or at its last known commit;
                <b>Remove From Stack&hellip;</b> takes it out of the stack.</li>
              <li><b>Delete Layer&hellip;</b> for the top layer without a pull request, with its local and,
                optionally, remote branch.</li>
              <li><b>Rename Branch&hellip;</b> for a layer without a pull request, here and on GitHub, and
                <b>Edit Title&hellip;</b> for a pull request.</li>
              <li><b>Publish as Draft&hellip;</b> and <b>Publish Ready for Review&hellip;</b> from a layer's
                menu, with an editable title and description.</li>
            </ul>
            <h3>0.10.0 &mdash; guided conflicts</h3>
            <ul>
              <li>When <code>gh stack rebase</code> stops, the IDE's conflicts dialog opens on its own.</li>
              <li>The banner says which layer stopped, its position in the stack and the commit git could not
                apply, and counts the files still in conflict.</li>
              <li>When none is left, the banner turns blue and offers <b>Continue</b>
                (<code>gh stack rebase --continue</code>). <i>Abort</i> asks first.</li>
              <li>The stack stays on screen during the rebase.</li>
            </ul>
            <h3>0.9.0 &mdash; merge the stack</h3>
            <ul>
              <li><b>Merge Stack&hellip;</b> and, from a layer, <b>Merge Up to Here&hellip;</b>: GitHub merges
                that pull request and every one below it at once, or none (<code>gh stack merge</code>).</li>
              <li>The dialog shows which layers go in, their review and CI, and only the merge methods the
                repository allows, remembering the last one. With a merge queue, they join the queue.</li>
              <li>It checks first that the number is not also a stack number, so no other stack is merged by
                mistake.</li>
              <li>Afterwards, <b>Sync and Prune</b> (<code>gh stack sync --prune</code>) deletes the merged
                branches.</li>
            </ul>
            <h3>0.8.0 &mdash; close a whole stack</h3>
            <ul>
              <li><b>Close Stack&hellip;</b>: unstack it, close its open pull requests with an optional
                comment, and delete its remote and local branches, one checkbox per step.</li>
              <li>In a safe order: unstack first, while the branches still exist. Local branches that differ
                from the remote are flagged and kept by default, and a branch that is the base of another stack
                is never deleted.</li>
            </ul>
            <h3>0.7.0 &mdash; each layer at a glance</h3>
            <ul>
              <li><b>Show Layer Changes</b> in a layer's menu: the IDE diff with what the layer adds on top
                of the one below, the same changes its pull request shows, even if the layer below moved
                on.</li>
              <li><b>Wrong base</b>: a layer whose pull request targets another branch than the layer below
                is marked, and <i>Change Pull Request Base</i> points it back
                (<code>gh pr edit &lt;url&gt; --base &lt;branch&gt;</code>).</li>
              <li>Each layer shows its size (<code>+120 &minus;30</code>), and <i>Conflicts</i> or
                <i>Behind</i> when GitHub cannot merge it as is.</li>
              <li>Narrower tooltips, with each command in its own code block and links in blue.</li>
              <li>Layers without a pull request say so once; the graph line is visible in dark themes;
                settings moved to Settings | Version Control | Upstack.</li>
            </ul>
            <h3>0.6.0 &mdash; what each option does, and what comes next</h3>
            <ul>
              <li>Every toolbar button, menu item, banner button and dialog option explains on hover what it
                does and the exact command it runs, with the real branch or pull request.</li>
              <li>A layer's right-click menu holds only that layer's actions. Whole-stack actions (Add Layer,
                Publish Stack) are in the toolbar and in the right-click outside the rows.</li>
              <li>After a rebase, a banner offers <b>Push Stack</b> (<code>gh stack push</code>) until the
                branches are pushed, from the IDE or the terminal.</li>
            </ul>
            <h3>0.5.0 &mdash; carry a change up without the trunk</h3>
            <ul>
              <li><b>Rebase Upstack</b> (<code>gh stack rebase --upstack --no-trunk</code>) carries a lower
                layer's commits to the layers above without fetching or rebasing onto the trunk, so the
                only conflicts are the ones the change causes.</li>
              <li>After a commit in the IDE on a layer that is not the top, a notification offers it, or it
                runs every time (Settings | Tools | Upstack).</li>
              <li>The <i>needs rebase</i> banner tells an outdated layer (rebase upstack) from a bottom
                layer behind the trunk (rebase the whole stack), and explains the difference once.</li>
              <li>Rebase in the toolbar is a menu: upstack, whole stack, downstack and layers only. Each
                layer has <i>Rebase Upstack from Here</i>.</li>
              <li>After a rebase, <b>Push Stack</b> (<code>gh stack push</code>).</li>
              <li>The first rebase in a repository asks whether to turn on <code>git rerere</code>, as gh
                stack does in the terminal, and stores the answer in the same keys.</li>
            </ul>
            <h3>0.4.0 &mdash; publish deciding pull request by pull request</h3>
            <ul>
              <li><b>Publish Stack…</b>: for each layer, ready for review or draft, and the title and
                description of new pull requests, proposed from their commits.</li>
              <li>Actions on the whole stack say <i>Stack</i>; every layer action has an icon; right-click
                opens the menu of the row under the mouse.</li>
            </ul>
            <h3>0.3.0 &mdash; a branch in two stacks</h3>
            <ul>
              <li>A branch that is a layer of one stack and the base of another (or the base of several
                stacks) is no longer shown as “not part of a stack”. The window says how many stacks it
                is in and lists them first, marked HEAD.</li>
              <li>Opening one of them checks out its highest layer that is not also the base of another
                stack, so gh stack can show it.</li>
              <li>New Stack from such a branch checks out the base of its stack first, as it already did
                from any other layer.</li>
            </ul>
            <h3>0.2.1</h3>
            <ul>
              <li>New Stack: the note about being on a layer of another stack and the command preview
                wrap to the dialog width instead of widening it. The command preview wraps the same
                way in Add Layer and Labels.</li>
            </ul>
            <h3>0.2.0 &mdash; stacks whose branches are gone</h3>
            <ul>
              <li>Local stacks whose branches were deleted (closing the PR, by hand) are marked
                <i>Branches deleted</i> instead of failing on checkout.</li>
              <li><b>Forget Stack</b> stops tracking such a stack locally without touching GitHub or
                your working tree; <b>Recreate on Another Base</b> starts the same layers again on
                any base, restoring their last commits.</li>
              <li>New Stack detects layer names still held by a stack without branches and cleans it
                up first; names taken by an active stack are rejected before running anything.</li>
              <li>New Stack shows the resulting stack as a graph, with the base grouped by local and
                remote-only branches.</li>
              <li>Remote-only stacks are fetched with <code>gh stack checkout</code>; local ones use the
                IDE checkout.</li>
              <li>Fixed: repositories whose remote uses an SSH alias
                (<code>git@github-personal:org/repo</code>) are now matched to their pull requests.</li>
            </ul>
            <h3>0.1.0</h3>
            <ul>
              <li>Stacks tool window: layers, pull requests, draft/ready state, labels, review and CI.</li>
              <li>Start a stack, add a layer, publish as drafts or ready for review, sync and rebase.</li>
              <li>Labels, ready/draft and <code>stack-final</code> from the Pull Requests menus.</li>
            </ul>
            """.trimIndent()
        }
    }

    // Solo los usa release.yml, y solo si estan los secretos del repositorio (ver
    // docs/development.md, «Publicar»). CERTIFICATE_CHAIN, PRIVATE_KEY y PRIVATE_KEY_PASSWORD
    // los da el generador de JetBrains; PUBLISH_TOKEN sale del perfil del Marketplace.
    signing {
        certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
        privateKey = providers.environmentVariable("PRIVATE_KEY")
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }

    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN")
        // Una version con sufijo (0.13.0-beta.1) sale al canal con ese nombre en vez de al
        // estable, que es como el Marketplace distingue las preliminares.
        channels = providers.gradleProperty("pluginVersion").map { version ->
            listOf(version.substringAfter('-', "").substringBefore('.').ifEmpty { "default" })
        }
    }

    // verifyPlugin corre contra la IDEA instalada: no descarga IDEs. Y es la garantia de
    // «nada de API interna»: el build FALLA si aparece un uso interno, deprecado,
    // experimental o de API que no se puede extender/sobrescribir.
    pluginVerification {
        failureLevel = listOf(
            FailureLevel.COMPATIBILITY_PROBLEMS,
            FailureLevel.INVALID_PLUGIN,
            FailureLevel.MISSING_DEPENDENCIES,
            FailureLevel.INTERNAL_API_USAGES,
            FailureLevel.NON_EXTENDABLE_API_USAGES,
            FailureLevel.OVERRIDE_ONLY_API_USAGES,
            FailureLevel.SCHEDULED_FOR_REMOVAL_API_USAGES,
            FailureLevel.DEPRECATED_API_USAGES,
            FailureLevel.EXPERIMENTAL_API_USAGES,
        )
        ides {
            if (localIde != null) {
                local(localIde)
            } else {
                create(IntelliJPlatformType.IntellijIdea, providers.gradleProperty("platformVersion"))
            }
        }
    }
}

tasks {
    wrapper {
        gradleVersion = providers.gradleProperty("gradleVersion").get()
    }

    // `./gradlew runIde -PrunIdeProject=/ruta/al/repo` abre ese proyecto en el sandbox.
    runIde {
        providers.gradleProperty("runIdeProject").orNull?.let { args(it) }
    }
}
