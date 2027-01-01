package com.upstack.gh

import com.upstack.stack.ActionsRun
import com.upstack.stack.GitHubRepo
import com.upstack.stack.LineNote
import com.upstack.stack.PullRequestState
import com.upstack.stack.ReviewBlob
import com.upstack.stack.ReviewDiff

/** Como se prepara el commit opcional de `gh stack add`. */
enum class Staging(val flag: String?) {
    /** `-A`: todo, incluidos los ficheros sin seguimiento. */
    ALL("-A"),

    /** `-u`: solo los cambios de ficheros con seguimiento. */
    TRACKED("-u"),

    /** Sin flag: lo que ya este en el indice. */
    STAGED(null),
}

data class LayerCommit(val message: String, val staging: Staging)

/** Que capas toca `gh stack rebase`. */
enum class RebaseScope(val flags: List<String>) {
    /** Trae el trunk y rebasa todas las capas, la de abajo sobre el trunk. */
    STACK(emptyList()),

    /**
     * Desde la capa actual hasta la cima, sin fetch ni trunk: lleva a las capas de encima lo
     * que cambio en una de abajo, y los unicos conflictos posibles son los de ese cambio. Sin
     * `--no-trunk`, desde la capa de abajo seria un rebase completo sobre el trunk.
     */
    UPSTACK(listOf("--upstack", "--no-trunk")),

    /** Desde el trunk hasta la capa actual. */
    DOWNSTACK(listOf("--downstack")),

    /** Todas las capas, cada una sobre la de debajo, sin fetch ni trunk. */
    LAYERS(listOf("--no-trunk")),
}

/** Como fusiona GitHub los PRs de `gh stack merge`. [graphql]: como lo nombra la API. */
enum class MergeMethod(val flag: String, val graphql: String) {
    SQUASH("--squash", "SQUASH"),
    MERGE("--merge", "MERGE"),
    REBASE("--rebase", "REBASE");

    companion object {
        fun parse(value: String?): MergeMethod? = entries.firstOrNull { it.name == value || it.graphql == value }
    }
}

/**
 * Los comandos que ejecuta el plugin, uno por operacion. Son exactamente los que se
 * escribirian en la terminal, y la pestana Log los muestra asi.
 */
object GhCommands {

    fun view(): List<String> = listOf("stack", "view", "--json")

    fun init(branches: List<String>, trunk: String?): List<String> = buildList {
        add("stack")
        add("init")
        if (!trunk.isNullOrBlank()) {
            add("--base")
            add(trunk)
        }
        addAll(branches)
    }

    fun add(branch: String, commit: LayerCommit?): List<String> = buildList {
        add("stack")
        add("add")
        if (commit != null) {
            commit.staging.flag?.let(::add)
            add("-m")
            add(commit.message)
        }
        add(branch)
    }

    /** `--auto` crea los PRs nuevos como draft; con `--open` todos quedan listos, tambien los que ya existian. */
    fun submit(ready: Boolean): List<String> =
        if (ready) listOf("stack", "submit", "--auto", "--open") else listOf("stack", "submit", "--auto")

    /** [prune]: borra tambien las ramas locales de las capas fusionadas. */
    fun sync(prune: Boolean = false): List<String> = if (prune) listOf("stack", "sync", "--prune") else listOf("stack", "sync")

    /**
     * Fusiona en GitHub, de una vez, el PR [pr] y todos los de debajo: o entran todos o ninguno.
     * Si la base usa cola de merge, entran en la cola. Sin [method] (cola de merge), gh-stack no
     * manda ninguno: la cola usa el suyo.
     *
     * Un numero suelto es para gh-stack primero un numero de pila y despues uno de PR: antes de
     * lanzarlo hay que comprobar que no haya una pila con ese numero (ver MergePlans.numberCheck).
     */
    fun merge(pr: Int, method: MergeMethod?): List<String> =
        listOfNotNull("stack", "merge", pr.toString(), "--yes", method?.flag)

    fun rebase(scope: RebaseScope = RebaseScope.STACK): List<String> = listOf("stack", "rebase") + scope.flags

    fun rebaseContinue(): List<String> = listOf("stack", "rebase", "--continue")

    fun rebaseAbort(): List<String> = listOf("stack", "rebase", "--abort")

    /** Las capas activas al remoto, cada una con `--force-with-lease`. No crea PRs. */
    fun push(): List<String> = listOf("stack", "push")

    fun top(): List<String> = listOf("stack", "top")

    /**
     * La pantalla interactiva de gh-stack para reestructurar la pila. El plugin no la ejecuta: no
     * tiene version sin terminal. Solo se copia y se ensena (ver StackFlows.removeFromStack).
     */
    fun modify(): List<String> = listOf("stack", "modify")

    /** Sube las ramas de la pila al remoto: tras uno de estos no queda nada rebasado sin subir. */
    fun pushesStack(args: List<String>): Boolean = args.take(2).let { it == push() || it == sync() || it == listOf("stack", "submit") }

    /** Deja de seguir en local la pila de la rama actual; GitHub no se toca. */
    fun unstackLocal(): List<String> = listOf("stack", "unstack", "--local")

    /**
     * Deshace en GitHub la pila de la rama actual y deja de seguirla en local. No cierra PRs
     * ni borra ramas. Si GitHub deja apilados PRs en cola o con auto-merge, sale bien pero
     * sigue registrandola en local.
     */
    fun unstack(): List<String> = listOf("stack", "unstack")

    /** Acepta numero de pila, numero o URL de PR, o nombre de rama. */
    fun checkout(target: String): List<String> = listOf("stack", "checkout", target)

    fun installExtension(): List<String> = listOf("extension", "install", "github/gh-stack")

    fun upgradeExtension(): List<String> = listOf("extension", "upgrade", "gh-stack")

    // ---- el entorno (ver EnvironmentCheck): todo lecturas, salvo [login].

    fun version(): List<String> = listOf("--version")

    fun stackVersion(): List<String> = listOf("stack", "--version")

    /** Las cuentas de cada host, sin el token. Sin sesion sale bien, con `hosts` vacio. */
    fun authStatus(): List<String> = listOf("auth", "status", "--json", "hosts")

    /** Para un gh anterior a `--json`: sale con 1 si no hay sesion. */
    fun authStatusText(): List<String> = listOf("auth", "status")

    /**
     * Lo mismo que pregunta gh-stack antes de escribir: si la API de pilas responde 404, las pilas
     * no estan activadas en el repositorio y `gh stack` sale con 9. Con un alias de
     * `~/.ssh/config` no se sabe el host: va sin `--hostname`, como [renameRemoteBranch].
     */
    fun stacksAvailable(repo: GitHubRepo): List<String> =
        listOf("api", "repos/${repo.owner}/${repo.name}/stacks?per_page=1") +
            if (repo.isSshAlias || repo.host == "github.com") emptyList() else listOf("--hostname", repo.host)

    /**
     * Inicia sesion por el navegador. Sin terminal gh no pregunta nada: imprime un codigo de un
     * solo uso y la pagina donde escribirlo, y espera a que se autorice. Sin `--git-protocol`:
     * no toca el protocolo de git que ya tenga configurado el host.
     */
    fun login(host: String): List<String> = listOf("auth", "login", "--web", "--hostname", host)

    /** [pr]: numero, URL o rama, como lo acepta `gh pr`. Ver [prSelector]. */
    fun markReady(pr: String, repo: GitHubRepo? = null): List<String> = listOf("pr", "ready") + prSelector(pr, repo)

    fun markDraft(pr: String, repo: GitHubRepo? = null): List<String> = listOf("pr", "ready") + prSelector(pr, repo) + "--undo"

    /** Titulo y descripcion de un PR. [pr] como en [markReady]. */
    fun editPr(pr: String, repo: GitHubRepo?, title: String, body: String): List<String> =
        listOf("pr", "edit") + prSelector(pr, repo) + listOf("--title", title, "--body", body)

    /** Only its description. */
    fun editBody(prUrl: String, body: String): List<String> = listOf("pr", "edit", prUrl, "--body", body)

    /** The id and the description of each of [numbers], as `pr12`. Only reads. */
    fun prBodies(repo: GitHubRepo, numbers: Collection<Int>): List<String> = listOf(
        "api", "graphql", "--hostname", repo.host, "-f", "owner=${repo.owner}", "-f", "name=${repo.name}",
        "-f", "query=query(\$owner: String!, \$name: String!) { repository(owner: \$owner, name: \$name) { " +
            numbers.distinct().joinToString(" ") { "pr$it: pullRequest(number: $it) { id body }" } + " } }",
    )

    /**
     * Cierra el PR. Sin `--delete-branch`, que borra a la vez la rama local y la remota: al
     * cerrar una pila cada borrado es una casilla aparte (ver ClosePlans).
     */
    fun closePr(prUrl: String, comment: String?): List<String> =
        listOf("pr", "close", prUrl) + if (comment.isNullOrBlank()) emptyList() else listOf("--comment", comment)

    /** Checks out the branch of a pull request that is not local yet: gh fetches it and sets what it tracks. */
    fun checkoutPr(prUrl: String): List<String> = listOf("pr", "checkout", prUrl)

    /** La descripcion de un PR, para editarla. Solo lee. */
    fun prBody(prUrl: String): List<String> = listOf("pr", "view", prUrl, "--json", "body")

    fun editTitle(prUrl: String, title: String): List<String> = listOf("pr", "edit", prUrl, "--title", title)

    /**
     * Renombra la rama [old] en GitHub. GitHub reapunta a [new] los PRs que la tienen como base, pero
     * **cierra** el PR cuya rama de origen es [old]: solo se usa con capas sin PR. Con un alias de
     * `~/.ssh/config` no se sabe el host: va sin `--hostname`, a github.com (o `GH_HOST`).
     */
    fun renameRemoteBranch(repo: GitHubRepo, old: String, new: String): List<String> =
        listOf("api", "--method", "POST", "repos/${repo.owner}/${repo.name}/branches/$old/rename", "-f", "new_name=$new") +
            if (repo.isSshAlias || repo.host == "github.com") emptyList() else listOf("--hostname", repo.host)

    /** La rama sobre la que se fusionaria el PR. */
    fun editBase(prUrl: String, base: String): List<String> = listOf("pr", "edit", prUrl, "--base", base)

    /**
     * Un PR por rama es el que acaba de crear `gh stack submit`, que aun no tiene URL conocida.
     * Con `--repo` gh no tiene que adivinar el repositorio cuando hay varios remotos.
     */
    private fun prSelector(pr: String, repo: GitHubRepo?): List<String> =
        if (repo == null) listOf(pr) else listOf(pr, "--repo", repo.cliName)

    fun editLabels(prUrl: String, toAdd: Collection<String>, toRemove: Collection<String>): List<String> = buildList {
        add("pr")
        add("edit")
        add(prUrl)
        for (label in toAdd) {
            add("--add-label")
            add(label)
        }
        for (label in toRemove) {
            add("--remove-label")
            add(label)
        }
    }

    /**
     * [color]: hex de 6 cifras sin `#`. `--force`: si ya existe se actualiza (color y
     * descripcion) en vez de fallar, y el reintento es idempotente.
     */
    fun createLabel(repo: GitHubRepo, name: String, color: String, description: String): List<String> = listOf(
        "label", "create", name,
        "--repo", repo.cliName,
        "--color", color,
        "--description", description,
        "--force",
    )

    fun repoLabels(repo: GitHubRepo): List<String> =
        listOf("label", "list", "--repo", repo.cliName, "--json", "name,color,description", "--limit", "1000")

    /** Brings what its base has to the branch of the pull request, on GitHub, with a merge commit. */
    fun updateBranch(prUrl: String): List<String> = listOf("pr", "update-branch", prUrl)

    fun prLabels(prUrl: String): List<String> = listOf("pr", "view", prUrl, "--json", "labels")

    /**
     * Los checks del ultimo commit del PR, uno por uno: estado, workflow y enlace. Solo lee. [pr]
     * como en [markReady]. Ver StackJson.parsePrChecks.
     */
    fun prChecks(pr: String, repo: GitHubRepo?): List<String> = listOf("pr", "checks") + prSelector(pr, repo) + listOf("--json", CHECK_FIELDS)

    /**
     * Los jobs de la ejecucion de GitHub Actions [run], con sus pasos, su estado y sus horas. Solo
     * lee. Con `--repo` el del enlace del check: gh no tiene que adivinarlo entre varios remotos.
     * Ver StackJson.parseRunJobs.
     */
    fun runJobs(run: ActionsRun): List<String> = listOf("run", "view", run.id.toString(), "--repo", run.repo.cliName, "--json", "jobs")

    /**
     * El log entero del job [job] de [run]. Solo lee. gh no sabe ya de que paso es cada linea (las
     * marca `UNKNOWN STEP`): las reparte JobLogs.split. `gh api .../logs` no vale: gh se niega a
     * imprimir los colores del log sin `--allow-escape-sequences`, que no tienen las versiones viejas.
     */
    fun jobLog(run: ActionsRun, job: Long): List<String> = listOf("run", "view", "--job", job.toString(), "--repo", run.repo.cliName, "--log")

    /**
     * Vuelve a lanzar los jobs que fallaron (y los cancelados) de la ejecucion [run], no la
     * ejecucion entera. Necesita permiso de escritura en el repositorio.
     */
    fun rerunFailed(run: ActionsRun): List<String> = listOf("run", "rerun", run.id.toString(), "--failed", "--repo", run.repo.cliName)

    /** Runs the job [job] of [run] again, with the ones that depend on it, whatever its result was. Its run has to have ended. */
    fun rerunJob(run: ActionsRun, job: Long): List<String> = listOf("run", "rerun", "--job", job.toString(), "--repo", run.repo.cliName)

    /** Stops every job of [run] that has not ended. */
    fun cancelRun(run: ActionsRun): List<String> = listOf("run", "cancel", run.id.toString(), "--repo", run.repo.cliName)

    /** Los campos de `gh pr checks --json` que usa la ventana de checks. */
    const val CHECK_FIELDS = "name,state,bucket,link,workflow,description,startedAt,completedAt"

    fun openPullRequests(repo: GitHubRepo, states: Set<PullRequestState> = setOf(PullRequestState.OPEN)): List<String> = buildList {
        require(states.isNotEmpty())
        addAll(listOf("api", "graphql", "--paginate", "--slurp"))
        if (!repo.isSshAlias) addAll(listOf("--hostname", repo.host))
        addAll(listOf("-f", "owner=${repo.owner}", "-f", "name=${repo.name}", "-f", "query=${pullRequestsQuery(states)}"))
    }

    /**
     * The Pull Requests list reads [pageSize] pull requests at a time, newest first, from the cursor of the previous page.
     * [stacks]: also where each one is in its stack. A GitHub Enterprise Server without stacked pull requests
     * rejects the whole query for those fields: OpenPullRequestReader asks again without them.
     */
    fun pullRequestsPage(
        repo: GitHubRepo, states: Set<PullRequestState>, after: String?, pageSize: Int, stacks: Boolean = true,
    ): List<String> = buildList {
        require(states.isNotEmpty() && pageSize in 1..100)
        addAll(listOf("api", "graphql"))
        if (!repo.isSshAlias) addAll(listOf("--hostname", repo.host))
        addAll(listOf("-f", "owner=${repo.owner}", "-f", "name=${repo.name}"))
        if (after != null) addAll(listOf("-f", "endCursor=$after"))
        val query = pullRequestsQuery(states).replace(
            "first: 100, after:", "first: $pageSize, orderBy: {field: CREATED_AT, direction: DESC}, after:",
        )
        addAll(listOf("-f", "query=${if (stacks) query.replace("nodes { number title", "nodes { $STACK_POSITION_FIELDS number title") else query}"))
    }

    /** The issues it closes when it gets in. */
    private const val CLOSES = "closingIssuesReferences(first: 10) { nodes { id number title url state stateReason } } "

    internal const val STACK_POSITION_FIELDS = "stack { number size } stackEntry { position }"

    /** The stack pull request [number] belongs to, with every layer as the Pull Requests list reads it. Only reads. */
    fun pullRequestStack(repo: GitHubRepo, number: Int): List<String> {
        require(number > 0)
        return listOf(
            "api", "graphql", "--hostname", repo.host,
            "-f", "owner=${repo.owner}", "-f", "name=${repo.name}", "-F", "number=$number", "-f", "query=$PULL_REQUEST_STACK_QUERY",
        )
    }

    private const val PULL_REQUEST_STACK_QUERY =
        "query(\$owner: String!, \$name: String!, \$number: Int!) { " +
            "repository(owner: \$owner, name: \$name) { pullRequest(number: \$number) { stack { number size baseRefName " +
            "entries(first: 100) { nodes { position pullRequest { " +
            "number title url state headRefName baseRefName isDraft author { login } createdAt " +
            "reviewDecision additions deletions changedFiles mergeable mergeStateStatus reviewThreads { totalCount } $CLOSES" +
            "labels(first: 100) { nodes { name color } } " +
            "commits(last: 1) { nodes { commit { statusCheckRollup { state } } } } } } } } } } }"

    /** A single state keeps the scalar form (`states: OPEN`); several become a list. */
    private fun pullRequestsQuery(states: Set<PullRequestState>): String {
        val ordered = PullRequestState.entries.filter { it in states }
        val argument = ordered.singleOrNull()?.name ?: ordered.joinToString(", ", "[", "]")
        return OPEN_PULL_REQUESTS_QUERY.replace("states: OPEN", "states: $argument")
    }

    private const val OPEN_PULL_REQUESTS_QUERY =
        "query(\$owner: String!, \$name: String!, \$endCursor: String) { " +
            "repository(owner: \$owner, name: \$name) { pullRequests(states: OPEN, first: 100, after: \$endCursor) { " +
            "nodes { number title url state headRefName baseRefName isDraft author { login } createdAt " +
            "reviewDecision additions deletions changedFiles mergeable mergeStateStatus reviewThreads { totalCount } viewerLatestReviewRequest { id } $CLOSES" +
            "labels(first: 100) { nodes { name color } labelPageInfo: pageInfo { hasNextPage endCursor } } " +
            "assignees(first: 100) { nodes { login } assigneePageInfo: pageInfo { hasNextPage endCursor } } " +
            "commits(last: 1) { nodes { commit { statusCheckRollup { state } } } } } " +
            "pageInfo { hasNextPage endCursor } } } }"

    fun pullRequestLabels(repo: GitHubRepo, number: Int): List<String> {
        require(number > 0)
        return listOf(
            "api", "graphql", "--hostname", repo.host, "--paginate", "--slurp",
            "-f", "owner=${repo.owner}", "-f", "name=${repo.name}", "-F", "number=$number", "-f", "query=$PULL_REQUEST_LABELS_QUERY",
        )
    }

    private const val PULL_REQUEST_LABELS_QUERY =
        "query(\$owner: String!, \$name: String!, \$number: Int!, \$endCursor: String) { " +
            "repository(owner: \$owner, name: \$name) { pullRequest(number: \$number) { number " +
            "labels(first: 100, after: \$endCursor) { nodes { name color } pageInfo { hasNextPage endCursor } } } } }"

    fun pullRequestAssignees(repo: GitHubRepo, number: Int): List<String> {
        require(number > 0)
        return listOf(
            "api", "graphql", "--hostname", repo.host, "--paginate", "--slurp",
            "-f", "owner=${repo.owner}", "-f", "name=${repo.name}", "-F", "number=$number", "-f", "query=$PULL_REQUEST_ASSIGNEES_QUERY",
        )
    }

    private const val PULL_REQUEST_ASSIGNEES_QUERY =
        "query(\$owner: String!, \$name: String!, \$number: Int!, \$endCursor: String) { " +
            "repository(owner: \$owner, name: \$name) { pullRequest(number: \$number) { number " +
            "assignees(first: 100, after: \$endCursor) { nodes { login } pageInfo { hasNextPage endCursor } } } } }"

    fun reviewThreads(repo: GitHubRepo, number: Int): List<String> = listOf(
        "api", "graphql", "--hostname", repo.host, "--paginate", "--slurp",
        "-f", "owner=${repo.owner}", "-f", "name=${repo.name}", "-F", "number=$number", "-f", "query=$REVIEW_THREADS_QUERY",
    )

    fun reviewThreadComments(repo: GitHubRepo, threadId: String): List<String> = listOf(
        "api", "graphql", "--hostname", repo.host, "--paginate", "--slurp",
        "-f", "threadId=$threadId", "-f", "query=$REVIEW_COMMENTS_QUERY",
    )

    /** Marks a review conversation as resolved on GitHub, or [resolved] false: open again. */
    fun setThreadResolved(repo: GitHubRepo, threadId: String, resolved: Boolean): List<String> = listOf(
        "api", "graphql", "--hostname", repo.host,
        "-f", "threadId=$threadId", "-f", "query=" + if (resolved) RESOLVE_THREAD_MUTATION else UNRESOLVE_THREAD_MUTATION,
    )

    private const val RESOLVE_THREAD_MUTATION =
        "mutation(\$threadId: ID!) { resolveReviewThread(input: {threadId: \$threadId}) { thread { id isResolved } } }"

    private const val UNRESOLVE_THREAD_MUTATION =
        "mutation(\$threadId: ID!) { unresolveReviewThread(input: {threadId: \$threadId}) { thread { id isResolved } } }"

    /** Only the pull request page uses them. */
    private const val THREAD_COMMENT_EXTRAS =
        "authorAssociation lastEditedAt viewerCanUpdate isMinimized minimizedReason viewerCanDelete viewerCanMinimize reactionGroups { content viewerHasReacted reactors { totalCount } }"

    private const val REVIEW_THREADS_QUERY =
        "query(\$owner: String!, \$name: String!, \$number: Int!, \$endCursor: String) { " +
            "repository(owner: \$owner, name: \$name) { pullRequest(number: \$number) { " +
            "reviewThreads(first: 100, after: \$endCursor) { " +
            "nodes { id path line startLine originalLine originalStartLine diffSide startDiffSide isOutdated isResolved " +
            "comments(first: 100) { totalCount nodes { id body url author { login } createdAt diffHunk $THREAD_COMMENT_EXTRAS } } } " +
            "pageInfo { hasNextPage endCursor } } } } }"

    private const val REVIEW_COMMENTS_QUERY =
        "query(\$threadId: ID!, \$endCursor: String) { node(id: \$threadId) { ... on PullRequestReviewThread { " +
            "id comments(first: 100, after: \$endCursor) { nodes { id body url author { login } createdAt diffHunk $THREAD_COMMENT_EXTRAS } " +
            "pageInfo { hasNextPage endCursor } } } } }"

    // ---- the pull request page (PullRequestDetailPanel). Reads:

    /**
     * Everything the page of pull request [number] shows but its checks and code conversations. Only reads.
     * [extended]: also its stack, whether it is archived, team reviewers and the rules of its base; a server or a token
     * without them rejects the whole query, and PullRequestOverviewReader asks again without them.
     */
    fun pullRequestOverview(repo: GitHubRepo, number: Int, extended: Boolean = true): List<String> =
        onPullRequest(repo, number, if (extended) OVERVIEW_QUERY else REDUCED_OVERVIEW_QUERY)

    /** The checks of the last commit of the pull request, with the event that ran each one and whether it is required. Only reads. */
    fun pullRequestChecks(repo: GitHubRepo, number: Int): List<String> =
        onPullRequest(repo, number, CHECK_CONTEXTS_QUERY, paginated = true)

    /** The projects the pull request is in. Apart: the token needs the `read:project` scope, which `gh auth login` does not ask for. */
    fun pullRequestProjects(repo: GitHubRepo, number: Int): List<String> = onPullRequest(repo, number, PROJECTS_QUERY)

    /** Who can be asked for a review or assigned, and the open milestones. Only reads. */
    fun assignableUsers(repo: GitHubRepo): List<String> = onRepository(repo, ASSIGNABLE_USERS_QUERY)

    fun openMilestones(repo: GitHubRepo): List<String> = onRepository(repo, MILESTONES_QUERY)

    private fun onPullRequest(repo: GitHubRepo, number: Int, query: String, paginated: Boolean = false): List<String> {
        require(number > 0)
        return listOf("api", "graphql", "--hostname", repo.host) + (if (paginated) listOf("--paginate", "--slurp") else emptyList()) +
            listOf("-f", "owner=${repo.owner}", "-f", "name=${repo.name}", "-F", "number=$number", "-f", "query=$query")
    }

    private fun onRepository(repo: GitHubRepo, query: String): List<String> = listOf(
        "api", "graphql", "--hostname", repo.host, "--paginate", "--slurp",
        "-f", "owner=${repo.owner}", "-f", "name=${repo.name}", "-f", "query=$query",
    )

    // ---- and its writes:

    /**
     * Merges a pull request that is in no stack. [method]: null with a merge queue, which uses its own. [auto]:
     * GitHub merges it once what the base branch requires is met.
     */
    fun mergePr(prUrl: String, method: MergeMethod?, auto: Boolean): List<String> =
        listOfNotNull("pr", "merge", prUrl, method?.flag, "--auto".takeIf { auto })

    fun reopenPr(prUrl: String): List<String> = listOf("pr", "reopen", prUrl)

    fun commentOnPr(prUrl: String, body: String): List<String> = listOf("pr", "comment", prUrl, "--body", body)

    fun reviewPr(prUrl: String, verdict: ReviewVerdict, body: String): List<String> =
        listOf("pr", "review", prUrl, verdict.flag) + if (body.isBlank()) emptyList() else listOf("--body", body)

    fun lockPr(prUrl: String, locked: Boolean): List<String> = listOf("pr", if (locked) "lock" else "unlock", prUrl)

    fun editReviewers(prUrl: String, toAdd: Collection<String>, toRemove: Collection<String>): List<String> =
        editPeople(prUrl, "reviewer", toAdd, toRemove)

    /** `@me` is who is logged in. */
    fun editAssignees(prUrl: String, toAdd: Collection<String>, toRemove: Collection<String>): List<String> =
        editPeople(prUrl, "assignee", toAdd, toRemove)

    private fun editPeople(prUrl: String, who: String, toAdd: Collection<String>, toRemove: Collection<String>): List<String> =
        listOf("pr", "edit", prUrl) + toAdd.flatMap { listOf("--add-$who", it) } + toRemove.flatMap { listOf("--remove-$who", it) }

    /** [title] null: takes the pull request out of its milestone. */
    fun editMilestone(prUrl: String, title: String?): List<String> =
        listOf("pr", "edit", prUrl) + if (title == null) listOf("--remove-milestone") else listOf("--milestone", title)

    fun archivePr(repo: GitHubRepo, id: String, archived: Boolean): List<String> =
        mutation(repo, id, if (archived) ARCHIVE_MUTATION else UNARCHIVE_MUTATION)

    fun replyToThread(repo: GitHubRepo, threadId: String, body: String): List<String> =
        mutation(repo, threadId, REPLY_MUTATION, "body=$body")

    fun editComment(repo: GitHubRepo, kind: CommentKind, id: String, body: String): List<String> =
        mutation(repo, id, kind.mutation, "body=$body")

    /** The text of [id] as it is now: what is read right before changing a part of it. Only reads. */
    fun textOf(repo: GitHubRepo, id: String): List<String> = mutation(repo, id,
        "query(\$id: ID!) { node(id: \$id) { " + listOf("Issue", "PullRequest", "IssueComment", "PullRequestReview", "PullRequestReviewComment")
            .joinToString(" ") { "... on $it { ${if (it == "Issue" || it == "PullRequest") "title " else ""}body }" } + " } }")

    /** Takes the comment [id] away for good. */
    fun deleteComment(repo: GitHubRepo, kind: CommentKind, id: String): List<String> = mutation(repo, id,
        "mutation(\$id: ID!) { ${if (kind == CommentKind.CODE) "deletePullRequestReviewComment" else "deleteIssueComment"}(input: {id: \$id}) { clientMutationId } }")

    /** Hides the comment [id] for [reason], one of [HIDE_REASONS]; null shows it again. */
    fun hideComment(repo: GitHubRepo, id: String, reason: String?): List<String> = mutation(repo, id, "mutation(\$id: ID!) { " +
        (if (reason == null) "unminimizeComment(input: {subjectId: \$id})" else "minimizeComment(input: {subjectId: \$id, classifier: $reason})") + " { clientMutationId } }")

    /** Why a comment can be hidden, as GitHub names it. */
    val HIDE_REASONS: List<String> = listOf("OUTDATED", "RESOLVED", "DUPLICATE", "OFF_TOPIC", "LOW_QUALITY", "SPAM", "ABUSE")

    /** [content]: GitHub's name of the reaction (`THUMBS_UP`). */
    fun react(repo: GitHubRepo, subjectId: String, content: String, add: Boolean): List<String> =
        mutation(repo, subjectId, if (add) ADD_REACTION_MUTATION else REMOVE_REACTION_MUTATION, "content=$content")

    /** On the thing [id], its GraphQL identifier. */
    private fun mutation(repo: GitHubRepo, id: String, query: String, vararg fields: String): List<String> =
        listOf("api", "graphql", "--hostname", repo.host, "-f", "id=$id") + fields.flatMap { listOf("-f", it) } + listOf("-f", "query=$query")

    private const val ARCHIVE_MUTATION =
        "mutation(\$id: ID!) { archivePullRequest(input: {pullRequestId: \$id}) { clientMutationId } }"
    private const val UNARCHIVE_MUTATION =
        "mutation(\$id: ID!) { unarchivePullRequest(input: {pullRequestId: \$id}) { clientMutationId } }"
    private const val REPLY_MUTATION =
        "mutation(\$id: ID!, \$body: String!) { addPullRequestReviewThreadReply(input: {pullRequestReviewThreadId: \$id, body: \$body}) { clientMutationId } }"
    private const val ADD_REACTION_MUTATION =
        "mutation(\$id: ID!, \$content: ReactionContent!) { addReaction(input: {subjectId: \$id, content: \$content}) { clientMutationId } }"
    private const val REMOVE_REACTION_MUTATION =
        "mutation(\$id: ID!, \$content: ReactionContent!) { removeReaction(input: {subjectId: \$id, content: \$content}) { clientMutationId } }"

    private const val REACTIONS = "reactionGroups { content viewerHasReacted reactors { totalCount } }"
    private const val COMMENT_FIELDS =
        "id body url author { __typename login } authorAssociation lastEditedAt viewerCanUpdate isMinimized minimizedReason viewerCanDelete viewerCanMinimize $REACTIONS"

    private const val REDUCED_OVERVIEW_QUERY =
        "query(\$owner: String!, \$name: String!, \$number: Int!) { viewer { login } " +
            "repository(owner: \$owner, name: \$name) { pullRequest(number: \$number) { " +
            "id number title body url state isDraft locked createdAt lastEditedAt author { __typename login } editor { login } " +
            "baseRefName headRefName headRefOid additions deletions changedFiles reviewDecision mergeable mergeStateStatus " +
            "viewerCanUpdate viewerCanClose viewerCanReopen $REACTIONS " +
            "labels(first: 100) { nodes { name color } } assignees(first: 50) { nodes { login } } milestone { title url } " +
            "reviewRequests(first: 50) { nodes { requestedReviewer { __typename ... on User { login } ... on Mannequin { login } } } } " +
            "latestReviews(first: 100) { nodes { state author { login } } } " +
            "opinions: latestOpinionatedReviews(first: 100) { nodes { state author { login } } } " +
            "comments(last: 100) { totalCount nodes { $COMMENT_FIELDS createdAt } } " +
            "reviews(last: 100) { totalCount nodes { $COMMENT_FIELDS state submittedAt } } " +
            "closingIssuesReferences(first: 20) { nodes { id number title url state stateReason } } " +
            "participants(first: 50) { totalCount nodes { login } } " +
            "ready: timelineItems(last: 1, itemTypes: [READY_FOR_REVIEW_EVENT]) { nodes { ... on ReadyForReviewEvent { createdAt } } } " +
            "requests: timelineItems(last: 100, itemTypes: [REVIEW_REQUESTED_EVENT]) { nodes { ... on ReviewRequestedEvent { createdAt } } } " +
            "deployed: timelineItems(last: 50, itemTypes: [DEPLOYED_EVENT]) { nodes { ... on DeployedEvent { deployment { " +
            "environment createdAt latestStatus { state createdAt environmentUrl logUrl } } } } } } } }"

    private val OVERVIEW_QUERY = REDUCED_OVERVIEW_QUERY
        .replace("... on Mannequin { login }", "... on Mannequin { login } ... on Bot { login } ... on Team { name combinedSlug }")
        .replace(
            "isDraft locked ",
            "isDraft locked isArchived stack { number size } stackEntry { position } " +
                "baseRef { branchProtectionRule { requiredApprovingReviewCount requiresCodeOwnerReviews requiresConversationResolution } " +
                "rules(first: 100) { nodes { parameters { __typename ... on PullRequestParameters { " +
                "requiredApprovingReviewCount requireCodeOwnerReview requiredReviewThreadResolution } } } } } ",
        )
        .replace("nodes { requestedReviewer {", "nodes { asCodeOwner requestedReviewer {")

    private const val CHECK_CONTEXTS_QUERY =
        "query(\$owner: String!, \$name: String!, \$number: Int!, \$endCursor: String) { " +
            "repository(owner: \$owner, name: \$name) { pullRequest(number: \$number) { commits(last: 1) { nodes { commit { " +
            "statusCheckRollup { contexts(first: 100, after: \$endCursor) { nodes { __typename " +
            "... on CheckRun { name status conclusion startedAt completedAt detailsUrl title isRequired(pullRequestNumber: \$number) " +
            "checkSuite { workflowRun { event workflow { name } } } } " +
            "... on StatusContext { context state targetUrl description createdAt isRequired(pullRequestNumber: \$number) } } " +
            "pageInfo { hasNextPage endCursor } } } } } } } } }"

    private const val PROJECTS_QUERY =
        "query(\$owner: String!, \$name: String!, \$number: Int!) { repository(owner: \$owner, name: \$name) { " +
            "pullRequest(number: \$number) { projectItems(first: 20) { nodes { project { title url } } } } } }"

    private const val ASSIGNABLE_USERS_QUERY =
        "query(\$owner: String!, \$name: String!, \$endCursor: String) { repository(owner: \$owner, name: \$name) { " +
            "assignableUsers(first: 100, after: \$endCursor) { nodes { login } pageInfo { hasNextPage endCursor } } } }"

    private const val MILESTONES_QUERY =
        "query(\$owner: String!, \$name: String!, \$endCursor: String) { repository(owner: \$owner, name: \$name) { " +
            "milestones(first: 100, after: \$endCursor, states: OPEN) { nodes { title } pageInfo { hasNextPage endCursor } } } }"

    fun prRevisions(url: String): List<String> = listOf("pr", "view", url, "--json", "baseRefOid,headRefOid,changedFiles")

    fun prMergeBase(repo: GitHubRepo, base: String, head: String): List<String> {
        require(ReviewDiff.isCommitId(base) && ReviewDiff.isCommitId(head))
        return listOf("api", "repos/${repo.owner}/${repo.name}/compare/$base...$head?per_page=1", "--hostname", repo.host)
    }

    fun prFiles(repo: GitHubRepo, number: Int): List<String> {
        require(number > 0)
        return listOf("api", "repos/${repo.owner}/${repo.name}/pulls/$number/files?per_page=100", "--hostname", repo.host, "--paginate", "--slurp")
    }

    /**
     * A comment on the lines [from] to [to] of [path] in [commit], sent by itself. [new]: of the file as it is; else as it
     * was. GitHub only takes the lines that change and the three around them.
     */
    fun commentOnLines(repo: GitHubRepo, number: Int, commit: String, path: String, new: Boolean, from: Int, to: Int, body: String): List<String> {
        require(number > 0 && ReviewDiff.isCommitId(commit) && ReviewDiff.isSafePath(path) && from in 1..to)
        val side = if (new) "RIGHT" else "LEFT"
        return listOf("api", "--method", "POST", "repos/${repo.owner}/${repo.name}/pulls/$number/comments", "--hostname", repo.host,
            "-f", "commit_id=$commit", "-f", "path=$path") +
            (if (from < to) listOf("-F", "start_line=$from", "-f", "start_side=$side") else emptyList()) +
            listOf("-F", "line=$to", "-f", "side=$side", "-f", "body=$body")
    }

    /**
     * A review of [pullRequest], its GraphQL identifier, with comments on lines, which `gh pr review` does not take. All of
     * them are of the same commit. Each text is a variable of its own: nothing written in one can change what is asked.
     */
    fun reviewLines(repo: GitHubRepo, pullRequest: String, verdict: ReviewVerdict, body: String, notes: List<LineNote>): List<String> {
        val commit = notes.map { it.commit }.distinct().single()
        require(ReviewDiff.isCommitId(commit) && notes.all { ReviewDiff.isSafePath(it.path) && it.from in 1..it.to })
        val values = listOf("body" to body.trim()).filter { it.second.isNotEmpty() } +
            notes.flatMapIndexed { at, note -> listOf("path$at" to note.path, "text$at" to note.body) }
        val threads = notes.withIndex().joinToString(", ") { (at, note) ->
            val side = if (note.new) "RIGHT" else "LEFT"
            val start = if (note.from < note.to) "startLine: ${note.from}, startSide: $side, " else ""
            "{path: \$path$at, ${start}line: ${note.to}, side: $side, body: \$text$at}"
        }
        val said = if (body.isBlank()) "" else ", body: \$body"
        val query = "mutation(\$id: ID!" + values.joinToString("") { ", \$${it.first}: String!" } + ") { addPullRequestReview(input: " +
            "{pullRequestId: \$id, event: ${verdict.name}$said, commitOID: \"$commit\", threads: [$threads]}) { clientMutationId } }"
        return mutation(repo, pullRequest, query, *values.map { "${it.first}=${it.second}" }.toTypedArray())
    }

    /**
     * Little, but another answer when almost anything of the pull request changed. `updatedAt` alone is not enough: the
     * checks, and what is said or resolved in the conversations of the code, leave it as it was.
     */
    fun pullRequestPulse(repo: GitHubRepo, number: Int): List<String> = listOf(
        "api", "graphql", "--hostname", repo.host,
        "-f", "owner=${repo.owner}", "-f", "name=${repo.name}", "-F", "number=$number", "-f", "query=$PULSE_QUERY",
    )

    private const val PULSE_QUERY =
        "query(\$owner: String!, \$name: String!, \$number: Int!) { repository(owner: \$owner, name: \$name) { pullRequest(number: \$number) { " +
            "updatedAt state isDraft baseRefName baseRefOid headRefOid changedFiles mergeable mergeStateStatus reviewDecision " +
            "isInMergeQueue autoMergeRequest { enabledAt } comments { totalCount } reviews { totalCount } reviewRequests { totalCount } " +
            "commits(last: 1) { totalCount nodes { commit { statusCheckRollup { state contexts { totalCount " +
            "checkRunCountsByState { state count } statusContextCountsByState { state count } } } } } } " +
            "reviewThreads(last: 100) { totalCount nodes { isResolved isOutdated comments(last: 1) { totalCount nodes { updatedAt } } } } } } }"

    /** The files whoever asks marked as viewed, and their last reviews. */
    fun viewedFiles(repo: GitHubRepo, number: Int): List<String> = listOf(
        "api", "graphql", "--hostname", repo.host, "--paginate", "--slurp",
        "-f", "owner=${repo.owner}", "-f", "name=${repo.name}", "-F", "number=$number", "-f", "query=$VIEWED_FILES_QUERY",
    )

    private const val VIEWED_FILES_QUERY =
        "query(\$owner: String!, \$name: String!, \$number: Int!, \$endCursor: String) { " +
            "repository(owner: \$owner, name: \$name) { pullRequest(number: \$number) { id " +
            "files(first: 100, after: \$endCursor) { nodes { path viewerViewedState } pageInfo { hasNextPage endCursor } } " +
            "reviews(last: 100) { nodes { viewerDidAuthor state body submittedAt commit { oid } comments(first: 1) { nodes { replyTo { id } } } } } } } }"

    /** [pullRequest]: its GraphQL identifier. */
    fun markViewed(repo: GitHubRepo, pullRequest: String, path: String, viewed: Boolean): List<String> {
        require(ReviewDiff.isSafePath(path))
        return mutation(repo, pullRequest, if (viewed) VIEWED_MUTATION else UNVIEWED_MUTATION, "path=$path")
    }

    private const val VIEWED_MUTATION =
        "mutation(\$id: ID!, \$path: String!) { markFileAsViewed(input: {pullRequestId: \$id, path: \$path}) { clientMutationId } }"
    private const val UNVIEWED_MUTATION =
        "mutation(\$id: ID!, \$path: String!) { unmarkFileAsViewed(input: {pullRequestId: \$id, path: \$path}) { clientMutationId } }"

    /** The texts of several files, each in its commit, in one question: `f0`, `f1`… in the order of [blobs]. */
    fun prFileContents(repo: GitHubRepo, blobs: List<ReviewBlob>): List<String> {
        require(blobs.isNotEmpty() && blobs.all { ReviewDiff.isSafePath(it.path) && ReviewDiff.isCommitId(it.commit) })
        val names = blobs.indices.joinToString("") { ", \$e$it: String!" }
        val objects = blobs.indices.joinToString(" ") { "f$it: object(expression: \$e$it) { __typename ... on Blob { isBinary isTruncated text } }" }
        return listOf("api", "graphql", "--hostname", repo.host, "-f", "owner=${repo.owner}", "-f", "name=${repo.name}") +
            blobs.flatMapIndexed { at, blob -> listOf("-f", "e$at=${blob.commit}:${blob.path}") } +
            listOf("-f", "query=query(\$owner: String!, \$name: String!$names) { repository(owner: \$owner, name: \$name) { $objects } }")
    }

    /** What git calls the content of each of [blobs], null where there is none, and whether the commit [reviewed] is there. */
    fun blobIds(repo: GitHubRepo, reviewed: String, blobs: List<ReviewBlob>): List<String> {
        require(blobs.all { ReviewDiff.isSafePath(it.path) && ReviewDiff.isCommitId(it.commit) })
        val names = blobs.indices.joinToString("") { ", \$e$it: String!" }
        val objects = blobs.indices.joinToString(" ") { "f$it: object(expression: \$e$it) { oid }" }
        return listOf("api", "graphql", "--hostname", repo.host, "-f", "owner=${repo.owner}", "-f", "name=${repo.name}", "-f", "reviewed=$reviewed") +
            blobs.flatMapIndexed { at, blob -> listOf("-f", "e$at=${blob.commit}:${blob.path}") } +
            listOf("-f", "query=query(\$owner: String!, \$name: String!, \$reviewed: GitObjectID!$names) { repository(owner: \$owner, name: \$name) { reviewed: object(oid: \$reviewed) { oid } $objects } }")
    }

    /** Una sola llamada GraphQL para todos los PRs de la pila, en vez de un `gh pr view` por capa. */
    fun prDetails(repo: GitHubRepo, numbers: Collection<Int>): List<String> = listOf(
        "api", "graphql",
        "--hostname", repo.host,
        "-f", "owner=${repo.owner}",
        "-f", "name=${repo.name}",
        "-f", "query=${prDetailsQuery(numbers)}",
    )

    fun prDetailsQuery(numbers: Collection<Int>): String = buildString {
        append("query(\$owner: String!, \$name: String!) { repository(owner: \$owner, name: \$name) {")
        for (number in numbers.distinct()) {
            append(" pr").append(number).append(": pullRequest(number: ").append(number).append(") { ...Layer }")
        }
        append(" } } ")
        append(
            "fragment Layer on PullRequest { number title url state isDraft reviewDecision baseRefName " +
                "additions deletions changedFiles mergeable mergeStateStatus $CLOSES" +
                "labels(first: 30) { nodes { name color } } " +
                "commits(last: 1) { nodes { commit { statusCheckRollup { state } } } } }"
        )
    }

    /**
     * Los metodos de merge que admite el repositorio, el que prefiere el usuario y si [base] usa
     * cola de merge: lo mismo que pregunta `gh stack merge` antes de fusionar. Solo lee.
     */
    fun mergeSettings(repo: GitHubRepo, base: String): List<String> = listOf(
        "api", "graphql",
        "--hostname", repo.host,
        "-f", "owner=${repo.owner}",
        "-f", "name=${repo.name}",
        "-f", "base=$base",
        "-f", "qualified=refs/heads/$base",
        "-f", "query=$MERGE_SETTINGS_QUERY",
    )

    /** La pila de GitHub con numero [number], si existe (si no, `HTTP 404`). Solo lee. */
    fun remoteStack(repo: GitHubRepo, number: Int): List<String> =
        listOf("api", "repos/${repo.owner}/${repo.name}/stacks/$number", "--hostname", repo.host)

    /** La linea que se pegaria en la terminal. */
    fun display(args: List<String>, tool: Tool = Tool.GH): String = buildString {
        append(tool.command)
        for (arg in args) {
            append(' ')
            // La consulta GraphQL es ruido en el log: se abrevia.
            if (arg.startsWith("query=") && arg.length > 60) append("query='…'") else append(quote(arg))
        }
    }

    // La de RepoMergeConfig y BaseBranchUsesMergeQueue de gh-stack (merge_async.go de la v0.1.1), en una.
    private const val MERGE_SETTINGS_QUERY =
        "query(\$owner: String!, \$name: String!, \$base: String!, \$qualified: String!) { " +
            "repository(owner: \$owner, name: \$name) { " +
            "mergeCommitAllowed squashMergeAllowed rebaseMergeAllowed viewerDefaultMergeMethod " +
            "mergeQueue(branch: \$base) { id } " +
            "ref(qualifiedName: \$qualified) { rules(first: 50) { nodes { type } } } } }"

    private val SAFE = Regex("[A-Za-z0-9_./:=@%+,-]+")

    private fun quote(arg: String): String =
        if (arg.matches(SAFE)) arg else "'" + arg.replace("'", "'\\''") + "'"

    /**
     * Motivo por el que git rechazaria [name] como rama (`git check-ref-format`), o null si
     * es valido. Se comprueba en los dialogos para no lanzar un comando que va a fallar.
     */
    fun branchNameProblem(name: String): BranchNameProblem? = when {
        name.isBlank() -> BranchNameProblem.EMPTY
        name.any { it.isWhitespace() } -> BranchNameProblem.WHITESPACE
        name.any { it < ' ' || it == '\u007f' || it in "~^:?*[\\" } -> BranchNameProblem.CHARACTERS
        name.startsWith("-") || name.startsWith("/") || name.endsWith("/") ||
            name.endsWith(".") || name.endsWith(".lock") || name == "@" -> BranchNameProblem.BOUNDARY
        name.contains("..") || name.contains("@{") || name.contains("//") ||
            name.split('/').any { it.startsWith(".") } -> BranchNameProblem.SEQUENCE
        else -> null
    }
}

/** What a review says of the pull request, as `gh pr review` takes it. */
enum class ReviewVerdict(val flag: String) { COMMENT("--comment"), APPROVE("--approve"), REQUEST_CHANGES("--request-changes") }

/** What has a text that is written on GitHub: each is edited with its own mutation. */
enum class CommentKind(internal val mutation: String) {
    COMMENT("mutation(\$id: ID!, \$body: String!) { updateIssueComment(input: {id: \$id, body: \$body}) { clientMutationId } }"),
    REVIEW("mutation(\$id: ID!, \$body: String!) { updatePullRequestReview(input: {pullRequestReviewId: \$id, body: \$body}) { clientMutationId } }"),
    CODE("mutation(\$id: ID!, \$body: String!) { updatePullRequestReviewComment(input: {pullRequestReviewCommentId: \$id, body: \$body}) { clientMutationId } }"),
    PULL_REQUEST("mutation(\$id: ID!, \$body: String!) { updatePullRequest(input: {pullRequestId: \$id, body: \$body}) { clientMutationId } }"),
    ISSUE("mutation(\$id: ID!, \$body: String!) { updateIssue(input: {id: \$id, body: \$body}) { clientMutationId } }"),
}

enum class BranchNameProblem { EMPTY, WHITESPACE, CHARACTERS, BOUNDARY, SEQUENCE }
