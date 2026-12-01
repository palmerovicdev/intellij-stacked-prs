package com.upstack.stack

import com.upstack.gh.GhAccount
import com.upstack.gh.MergeMethod
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.time.Instant

/**
 * Lectura de las salidas JSON de `gh`. Con el arbol de kotlinx.serialization que ya trae
 * el IDE: sin plugin de compilador y sin empaquetar ninguna libreria.
 *
 * Todo es tolerante: un campo que falta o cambia de tipo da un valor por defecto, no una
 * excepcion. Solo falla lo que no es JSON o no tiene la forma basica esperada.
 */
object StackJson {

    /** `gh stack view --json`. */
    fun parseView(text: String): StackSnapshot {
        val root = parse(text) as? JsonObject ?: throw IllegalArgumentException("expected a JSON object")
        val layers = (root["branches"] as? JsonArray).orEmpty().mapNotNull { element ->
            val branch = element as? JsonObject ?: return@mapNotNull null
            val name = branch.string("name") ?: return@mapNotNull null
            val pr = (branch["pr"] as? JsonObject)?.let { pr ->
                val number = pr.int("number") ?: return@let null
                PrRef(number, pr.string("url").orEmpty(), pr.string("state") ?: "OPEN")
            }
            StackLayer(
                branch = name,
                isCurrent = branch.bool("isCurrent"),
                isMerged = branch.bool("isMerged"),
                isQueued = branch.bool("isQueued"),
                needsRebase = branch.bool("needsRebase"),
                pr = pr,
                head = branch.string("head")?.takeIf { it.isNotEmpty() },
                base = branch.string("base")?.takeIf { it.isNotEmpty() },
            )
        }
        return StackSnapshot(
            trunk = root.string("trunk").orEmpty(),
            currentBranch = root.string("currentBranch").orEmpty(),
            layers = layers,
        )
    }

    /**
     * La respuesta de [com.upstack.gh.GhCommands.prDetails]. Si GitHub devolvio errores
     * parciales (un PR borrado, por ejemplo) se lee lo que haya llegado.
     */
    fun parsePrDetails(text: String): Map<Int, PrDetails> {
        val root = parse(text) as? JsonObject ?: return emptyMap()
        val repository = (root["data"] as? JsonObject)?.get("repository") as? JsonObject ?: return emptyMap()
        return repository.values.mapNotNull { element -> (element as? JsonObject)?.let(::parsePrDetailsNode) }
            .associateBy { it.number }
    }

    internal fun parsePrDetailsNode(pr: JsonObject): PrDetails? {
        val number = pr.int("number") ?: return null
        val labels = ((pr["labels"] as? JsonObject)?.get("nodes") as? JsonArray).orEmpty().mapNotNull { node ->
            val label = node as? JsonObject ?: return@mapNotNull null
            PrLabel(label.string("name") ?: return@mapNotNull null, label.string("color").orEmpty())
        }
        val rollup = (((pr["commits"] as? JsonObject)?.get("nodes") as? JsonArray)
            ?.firstOrNull() as? JsonObject)
            ?.obj("commit")?.obj("statusCheckRollup")?.string("state")
        val additions = pr.int("additions")
        val deletions = pr.int("deletions")
        return PrDetails(
            number = number,
            title = pr.string("title").orEmpty(),
            url = pr.string("url").orEmpty(),
            state = PrState.parse(pr.string("state")),
            isDraft = pr.bool("isDraft"),
            review = ReviewDecision.parse(pr.string("reviewDecision")),
            checks = ChecksState.parse(rollup),
            labels = labels,
            baseRef = pr.string("baseRefName").orEmpty(),
            size = if (additions != null && deletions != null) PrSize(additions, deletions, pr.int("changedFiles") ?: 0) else null,
            // GitHub calcula las dos cosas en segundo plano: mientras tanto dice UNKNOWN.
            hasConflicts = pr.string("mergeable") == "CONFLICTING",
            isBehind = pr.string("mergeStateStatus") == "BEHIND",
            reviewThreads = pr.obj("reviewThreads")?.int("totalCount"),
        )
    }

    /**
     * `gh pr checks --json name,state,bucket,link,workflow,description,startedAt,completedAt`. null si no es una
     * lista JSON (gh fallo, o no hay checks y lo dijo por stderr).
     */
    fun parsePrChecks(text: String): List<PrCheck>? =
        (parse(text) as? JsonArray)?.mapNotNull { element ->
            val check = element as? JsonObject ?: return@mapNotNull null
            val link = check.string("link").orEmpty()
            PrCheck(
                name = check.string("name") ?: return@mapNotNull null,
                status = CheckStatus.of(check.string("bucket"), check.string("state")),
                workflow = check.string("workflow").orEmpty(),
                link = link,
                description = check.string("description").orEmpty(),
                run = ActionsRun.fromLink(link),
                startedAt = check.instant("startedAt"),
                completedAt = check.instant("completedAt"),
            )
        }

    /**
     * `gh run view RUN --json jobs`: cada job con sus pasos, su estado y sus horas. null si no es
     * esa salida (gh fallo).
     */
    fun parseRunJobs(text: String): List<ActionsJob>? {
        val jobs = ((parse(text) as? JsonObject)?.get("jobs") as? JsonArray) ?: return null
        return jobs.mapNotNull { element ->
            val job = element as? JsonObject ?: return@mapNotNull null
            ActionsJob(
                id = job.long("databaseId") ?: return@mapNotNull null,
                name = job.string("name") ?: return@mapNotNull null,
                status = StepStatus.of(job.string("status"), job.string("conclusion")),
                url = job.string("url").orEmpty(),
                steps = (job["steps"] as? JsonArray).orEmpty().mapNotNull { stepElement ->
                    val step = stepElement as? JsonObject ?: return@mapNotNull null
                    JobStep(
                        number = step.int("number") ?: return@mapNotNull null,
                        name = step.string("name") ?: return@mapNotNull null,
                        status = StepStatus.of(step.string("status"), step.string("conclusion")),
                        startedAt = step.instant("startedAt"),
                        completedAt = step.instant("completedAt"),
                    )
                },
                startedAt = job.instant("startedAt"),
                completedAt = job.instant("completedAt"),
            )
        }
    }

    /** `gh pr view --json body`: la descripcion, o null si no es la salida esperada. */
    fun parsePrBody(text: String): String? = runCatching { (parse(text) as? JsonObject)?.string("body") }.getOrNull()

    /** `gh label list --json name,color,description`. */
    fun parseRepoLabels(text: String): List<RepoLabel> =
        (parse(text) as? JsonArray).orEmpty().mapNotNull { element ->
            val label = element as? JsonObject ?: return@mapNotNull null
            RepoLabel(
                name = label.string("name") ?: return@mapNotNull null,
                color = label.string("color").orEmpty(),
                description = label.string("description").orEmpty(),
            )
        }

    /** `gh pr view --json labels`: solo los nombres. */
    fun parsePrLabelNames(text: String): Set<String> {
        val root = parse(text) as? JsonObject ?: return emptySet()
        return (root["labels"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.string("name") }
            .toCollection(LinkedHashSet())
    }

    /**
     * La respuesta de [com.upstack.gh.GhCommands.mergeSettings]. null si no llego el
     * repositorio o no dice ningun metodo: entonces no se sabe, y GitHub lo comprueba al fusionar.
     */
    fun parseMergeSettings(text: String): MergeSettings? {
        val root = parse(text) as? JsonObject ?: return null
        val repository = root.obj("data")?.obj("repository") ?: return null
        val allowed = buildSet {
            if (repository.bool("squashMergeAllowed")) add(MergeMethod.SQUASH)
            if (repository.bool("mergeCommitAllowed")) add(MergeMethod.MERGE)
            if (repository.bool("rebaseMergeAllowed")) add(MergeMethod.REBASE)
        }
        val rules = (repository.obj("ref")?.obj("rules")?.get("nodes") as? JsonArray).orEmpty()
        val queue = repository["mergeQueue"] is JsonObject || rules.any { (it as? JsonObject)?.string("type") == "MERGE_QUEUE" }
        if (allowed.isEmpty() && !queue) return null
        return MergeSettings(allowed, MergeMethod.parse(repository.string("viewerDefaultMergeMethod")), queue)
    }

    /**
     * `gh api repos/OWNER/REPO/stacks/N`: los numeros de sus PRs, de abajo arriba. null si no
     * tiene la forma de una pila.
     */
    fun parseRemoteStackPrs(text: String): List<Int>? {
        val root = parse(text) as? JsonObject ?: return null
        val prs = root["pull_requests"] as? JsonArray ?: return null
        return prs.mapNotNull { (it as? JsonObject)?.int("number") }
    }

    /**
     * `gh auth status --json hosts`: las cuentas de cada host, la activa primero como las da gh.
     * null si no es ese JSON (un gh anterior a `--json`); vacio si no hay sesion.
     */
    fun parseAuthHosts(text: String): List<GhAccount>? {
        val hosts = (parse(text) as? JsonObject)?.obj("hosts") ?: return null
        return hosts.entries.flatMap { (host, accounts) ->
            (accounts as? JsonArray).orEmpty().mapNotNull { element ->
                val account = element as? JsonObject ?: return@mapNotNull null
                GhAccount(
                    host = host,
                    login = account.string("login").orEmpty(),
                    active = account.bool("active"),
                    valid = account.string("state") == "success",
                    source = account.string("tokenSource").orEmpty(),
                    error = account.string("error")?.takeIf { it.isNotBlank() },
                )
            }
        }
    }

    /**
     * El fichero `.git/gh-stack`. Es estado interno de gh-stack, asi que solo se lee el
     * esquema conocido (1) y solo para listar pilas; nunca se escribe.
     */
    fun parseLocalStacks(text: String): List<LocalStack> {
        val root = parse(text) as? JsonObject ?: return emptyList()
        if (root.int("schemaVersion") != 1) return emptyList()
        return (root["stacks"] as? JsonArray).orEmpty().mapNotNull { element ->
            val stack = element as? JsonObject ?: return@mapNotNull null
            val trunk = stack.obj("trunk")?.string("branch") ?: return@mapNotNull null
            val entries = (stack["branches"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val branches = entries.mapNotNull { it.string("branch") }
            val heads = entries.mapNotNull { entry ->
                val branch = entry.string("branch") ?: return@mapNotNull null
                entry.string("head")?.takeIf { it.isNotEmpty() }?.let { branch to it }
            }.toMap()
            if (branches.isEmpty()) null else LocalStack(trunk, branches, heads)
        }
    }

    /** Ubicacion del conflicto en el diario compartido de gh-stack 0.2. */
    fun parseRebaseWorktree(text: String): Pair<String?, String?>? {
        val root = parse(text) as? JsonObject ?: return null
        val worktrees = root.obj("worktrees") ?: return null
        val branch = worktrees.string("pending") ?: root.string("conflictBranch")
        val location = branch?.let { worktrees.obj("owners")?.obj(it) } ?: worktrees.obj("origin")
        return branch to location?.string("path")
    }

    // gh escribe avisos por stderr, pero por si alguna version los mezcla con la salida,
    // se empieza en el primer caracter que abre JSON.
    private fun parse(text: String): JsonElement? {
        val start = text.indexOfFirst { it == '{' || it == '[' }
        if (start < 0) return null
        return try {
            Json.parseToJsonElement(text.substring(start))
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: false

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

    // GitHub da 0001-01-01T00:00:00Z a lo que aun no empezo o no acabo.
    private fun JsonObject.instant(key: String): Instant? =
        string(key)?.let { runCatching { Instant.parse(it) }.getOrNull() }?.takeIf { it.isAfter(Instant.EPOCH) }
}
