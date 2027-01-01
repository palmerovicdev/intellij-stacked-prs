package com.upstack.stack

import com.intellij.dvcs.repo.VcsRepositoryMappingListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.ChangeListListener
import com.intellij.openapi.vfs.VirtualFile
import com.upstack.UpstackBundle.message
import com.upstack.gh.Environment
import com.upstack.gh.GhCommands
import com.upstack.gh.GhExit
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhReads
import com.upstack.gh.GhResult
import com.upstack.settings.UpstackProjectSettings
import com.upstack.settings.UpstackSettings
import git4idea.branch.GitBrancher
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryChangeListener
import git4idea.repo.GitRepositoryManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * El estado de la pila del proyecto y todas las escrituras.
 *
 * La lectura es `gh stack view --json` (mas una consulta GraphQL para draft, labels, review
 * y CI) y se repite cuando git cambia de verdad (rama, commits o refs) y, mientras la ventana la
 * ensena, cada tanto segun Settings. Las escrituras ([WriteQueue]) son
 * los mismos comandos `gh` que se usarian en la terminal, de una en una, con progreso,
 * registro en la pestana Log y refresco del IDE al terminar.
 */
@Service(Service.Level.PROJECT)
class StackService(private val project: Project, private val cs: CoroutineScope) {

    private val _state = MutableStateFlow<StackState>(StackState.Loading)

    /** La pila que se veia en cada repositorio al pasar a otro: al volver no se empieza en blanco. */
    private val leftStacks = ConcurrentHashMap<VirtualFile, StackState.Loaded>()
    val state: StateFlow<StackState> = _state.asStateFlow()

    private val _removals = MutableStateFlow<Map<VirtualFile, Set<String>>>(emptyMap())

    /**
     * Por raiz de repositorio, las capas cuya rama se recupero para sacarlas de la pila con
     * `gh stack modify`, que solo se puede hacer en la terminal. La ventana lo recuerda mientras
     * sigan en la pila.
     */
    val removals: StateFlow<Map<VirtualFile, Set<String>>> = _removals.asStateFlow()

    val log = StackLog()

    /** Lo que se escribe, de una en una. */
    private val writes = WriteQueue(project, cs, this)

    /** El rebase de la pila: empezarlo, seguirlo, sus conflictos y lo que queda por subir. */
    val rebases = Rebases(project, cs, this)

    /** Que `gh` hay y con que sesion. */
    val environment = EnvironmentService(project, cs, this)

    /** Titulo de la escritura en curso, o null. Nunca hay dos a la vez. */
    val running: StateFlow<String?> get() = writes.running

    fun execute(operation: Operation): Job = writes.execute(operation)

    // CONFLATED: cien eventos seguidos de git se quedan en un refresco.
    private val refreshRequests = Channel<Unit>(Channel.CONFLATED)
    private val reads: GhReads get() = GhReads.getInstance(project)

    @Volatile
    private var lastFingerprint: String? = null

    /** La pestana Stack esta en pantalla (ver [setStackShown]): solo entonces hay refresco periodico. */
    @Volatile
    private var stackShown = false

    /** Cuando se pidio o termino la ultima lectura ([System.nanoTime]): el refresco periodico cuenta desde ahi. */
    @Volatile
    private var lastRead = System.nanoTime()

    /** Una lectura esta en marcha, ya pasada la pausa: el refresco periodico no la corta con otra. */
    @Volatile
    private var reading = false

    /** Lo que dura un segundo del refresco periodico. Los tests lo acortan: el minimo son 10 s. */
    internal var periodicSecondMs = 1_000L

    init {
        cs.launch {
            refreshRequests.receiveAsFlow().collectLatest {
                delay(REFRESH_DEBOUNCE_MS)
                reading = true
                try {
                    refreshNow()
                } finally {
                    reading = false
                    lastRead = System.nanoTime()
                }
            }
        }
        cs.launch { refreshPeriodically() }
        requestRefresh()
    }

    /** Una escritura descubrio que no hay `gh`. */
    internal fun ghMissing() { _state.value = StackState.GhMissing }

    fun requestRefresh() {
        lastRead = System.nanoTime()
        refreshRequests.trySend(Unit)
    }

    /** La ventana avisa cuando su pestana Stack entra o sale de la pantalla. */
    fun setStackShown(shown: Boolean) {
        stackShown = shown
    }

    /**
     * El refresco periodico de Settings: lo de fuera del IDE (PRs revisados, checks que acaban,
     * `gh stack` en la terminal sin mover refs) no avisa. Cada segundo mira si toca: intervalo
     * encendido, pestana Stack en pantalla y el IDE con el foco, ninguna escritura en marcha (la que acaba ya relee) ni
     * lectura a medias, y el intervalo cumplido desde la ultima lectura, la pidiera quien la pidiera.
     * El ajuste se lee en cada vuelta: Apply vale sin reiniciar. Termina con el servicio.
     */
    private suspend fun refreshPeriodically() {
        while (true) {
            delay(periodicSecondMs)
            val seconds = UpstackSettings.getInstance().refreshIntervalSeconds
            if (seconds <= 0 || !stackShown || !ApplicationManager.getApplication().isActive || reading || running.value != null) continue
            val interval = TimeUnit.MILLISECONDS.toNanos(seconds * periodicSecondMs)
            if (System.nanoTime() - lastRead >= interval) requestRefresh()
        }
    }

    fun launch(block: suspend CoroutineScope.() -> Unit): Job = cs.launch(block = block)

    // ---------------------------------------------------------------- repositorios

    fun repositories(): List<GitRepository> = GitRepositoryManager.getInstance(project).repositories

    /** El repositorio que se muestra: el elegido, el de la raiz del proyecto o el primero. */
    fun repository(): GitRepository? {
        val all = repositories()
        val chosen = UpstackProjectSettings.getInstance(project).repositoryRoot
        return all.firstOrNull { it.root.path == chosen }
            ?: all.firstOrNull { it.root.path == project.basePath }
            ?: all.firstOrNull()
    }

    fun selectRepository(repository: GitRepository) {
        UpstackProjectSettings.getInstance(project).repositoryRoot = repository.root.path
        (_state.value as? StackState.Loaded)?.let { leftStacks[it.repo.root] = it }
        // La que se veia la ultima vez, mientras se lee otra vez.
        _state.value = leftStacks.remove(repository.root)?.let { it.copy(detailsLoading = it.details.isNotEmpty()) } ?: StackState.Loading
        requestRefresh()
    }

    // Entre los ya conocidos, sin getRepositoryForRoot: ese actualiza el repositorio de forma
    // sincrona y la plataforma lo prohibe en el EDT, que es desde donde se llama esto.
    fun repositoryFor(ref: RepoRef): GitRepository? = repositories().firstOrNull { it.root == ref.root }

    /** El repositorio abierto cuyo remoto apunta a [github], si lo hay. */
    fun repositoryFor(github: GitHubRepo): GitRepository? =
        repositories().firstOrNull { repository -> remotesOf(repository).any { it.sameAs(github) } }

    fun githubOf(repository: GitRepository): GitHubRepo? {
        val preferred = UpstackProjectSettings.getInstance(project).remote
        return repository.remotes
            .sortedBy { remote ->
                when (remote.name) {
                    preferred -> 0
                    "origin" -> 1
                    "upstream" -> 2
                    else -> 3
                }
            }
            .firstNotNullOfOrNull { remote -> remote.urls.firstNotNullOfOrNull(GitHubRepo::fromRemoteUrl) }
    }

    private fun remotesOf(repository: GitRepository): List<GitHubRepo> =
        repository.remotes.flatMap { it.urls }.mapNotNull(GitHubRepo::fromRemoteUrl)

    internal fun onRepositoryChanged(repository: GitRepository) {
        if (repository.root != repository()?.root) return
        // Durante una escritura no: lo que git deja entre un paso y otro no es la pila, y leerlo
        // pinta bandas de un momento que ya paso. La que queda la lee el refresco con el que
        // termina [execute].
        if (running.value != null) return
        // Git4Idea avisa tambien de cambios que no mueven la pila (config, indice...): solo
        // se refresca si cambio la rama, un commit o alguna ref.
        if (fingerprint(repository) != lastFingerprint) requestRefresh()
    }

    private fun fingerprint(repository: GitRepository): String = buildString {
        append(repository.root.path).append('|')
        append(repository.currentBranchName).append('|')
        append(repository.currentRevision).append('|')
        append(repository.state)
        val branches = repository.branches
        (branches.localBranches + branches.remoteBranches).sortedBy { it.fullName }.forEach { branch ->
            append('|').append(branch.fullName).append('=').append(branches.getHash(branch)?.asString())
        }
    }

    // ---------------------------------------------------------------- lectura

    private suspend fun refreshNow() {
        val repository = repository()
        if (repository == null) {
            _state.value = StackState.NoRepository
            return
        }
        // Lo que el IDE recuerda de git puede ir por detras de la terminal: una rama recien creada no estaria, y borrar
        // su capa la dejaria sin borrar.
        repository.update()
        lastFingerprint = fingerprint(repository)
        val ref = repoRef(repository)
        // Antes de leer: si ya estaba, el rebase termino antes que esta lectura, que lo vera hecho.
        val rebased = rebases.unread(ref.root)
        try {
            coroutineScope { readStack(repository, ref, rebased) }
        } catch (_: GhNotFoundException) {
            _state.value = StackState.GhMissing
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.value = StackState.Failed(ref, e.message ?: e.toString())
        }
    }

    private suspend fun CoroutineScope.readStack(repository: GitRepository, ref: RepoRef, rebased: Set<String>?) {
        val before = (_state.value as? StackState.Loaded)?.takeIf { it.repo.root == ref.root }
        // Lo normal es que sigan siendo los mismos PRs: sus datos se piden ya, sin esperar a `view`.
        val early = before?.snapshot?.let { old -> DetailsCall.of(ref, old) }?.let { call ->
            call to async { runCatching { reads.read(ref.root.toNioPath(), call.args) } }
        }
        try {
            val result = reads.readAlone(ref.root.toNioPath(), GhCommands.view())
            if (!result.isMissingExtension) environment.checkVersionOnce(ref.root.toNioPath())
            val branch = repository.currentBranchName
            val previous = (_state.value as? StackState.Loaded)?.takeIf { it.repo.root == ref.root }
            when {
                result.ok -> StackJson.parseView(result.stdout).let {
                    showSnapshot(ref, it, missingBranches(repository, it), localStacks(repository), rebased, early)
                }
                // Con el rebase parado HEAD esta suelto y gh-stack no sabe en que rama esta (lee
                // `git symbolic-ref HEAD`): `view` sale con 2. La pila de antes sigue siendo esa.
                result.exitCode == GhExit.NOT_IN_STACK && ref.stackRebaseInProgress && previous != null ->
                    _state.value = previous.copy(repo = ref)
                // En `view --json` el 6 solo significa «la rama esta en varias pilas» (view.go de la v0.1.1).
                result.exitCode == GhExit.DISAMBIGUATE && branch != null ->
                    _state.value = StackState.InSeveralStacks(ref, branch, localStacks(repository))
                result.exitCode == GhExit.NOT_IN_STACK || result.exitCode == GhExit.DISAMBIGUATE ->
                    _state.value = StackState.NotInStack(ref, branch, localStacks(repository))
                result.isMissingExtension -> _state.value = StackState.ExtensionMissing
                else -> _state.value = StackState.Failed(ref, result.problem)
            }
        } finally {
            early?.second?.cancel(null)
        }
    }

    /** Los datos de los PRs de una pila: la misma pregunta vale para dos lecturas suyas. */
    private data class DetailsCall(val args: List<String>) {
        companion object {
            /** null si la pila no tiene PRs o no se sabe su repositorio de GitHub. */
            fun of(ref: RepoRef, snapshot: StackSnapshot): DetailsCall? {
                val numbers = snapshot.layers.mapNotNull { it.pr?.number }.toSet().ifEmpty { return null }
                return DetailsCall(GhCommands.prDetails(githubOf(ref, snapshot) ?: return null, numbers))
            }

            fun githubOf(ref: RepoRef, snapshot: StackSnapshot): GitHubRepo? =
                snapshot.layers.firstNotNullOfOrNull { layer -> layer.pr?.url?.let(GitHubRepo::fromPullRequestUrl) } ?: ref.github
        }
    }

    /** [rebased]: lo que habia en [Rebases.unread] al empezar la lectura de [snapshot]. */
    private suspend fun showSnapshot(
        ref: RepoRef,
        snapshot: StackSnapshot,
        missing: List<MissingBranch>,
        localStacks: List<LocalStackEntry>,
        rebased: Set<String>?,
        early: Pair<DetailsCall, Deferred<Result<GhResult>>>?,
    ) {
        val numbers = snapshot.layers.mapNotNull { it.pr?.number }.toSet()
        // Mientras llegan los datos nuevos se ensenan los anteriores: sin parpadeo.
        val previous = (_state.value as? StackState.Loaded)?.takeIf { it.repo.root == ref.root }
        val cached = previous?.details.orEmpty().filterKeys { it in numbers }
        // La que ya salio de la pila deja de estar pendiente de sacar.
        val layers = snapshot.layers.mapTo(HashSet()) { it.branch }
        _removals.update { all -> all[ref.root]?.let { all + (ref.root to it.filterTo(HashSet(), layers::contains)) } ?: all }
        // Lo elegido (lista o capas) vale mientras no cambie la rama; en otra, se empieza de nuevo.
        val listShown = previous?.takeIf { it.snapshot.currentBranch == snapshot.currentBranch }?.listShown
            ?: (snapshot.currentBranch == snapshot.trunk)
        val loaded = StackState.Loaded(
            ref, snapshot, cached, detailsLoading = numbers.isNotEmpty(), detailsError = null, missing = missing,
            localStacks = localStacks,
        ).let { it.copy(listShown = listShown && it.hasStackList) }
        _state.value = loaded
        // Con la pila rebasada ya en pantalla, y no antes: la banda de rebasar se va y la de subir
        // llega en este mismo refresco. Si entretanto se subio, ya no queda nada que apuntar.
        if (rebased != null) rebases.read(ref.root, rebased)
        if (numbers.isEmpty()) return

        val github = DetailsCall.githubOf(ref, snapshot)
        val call = DetailsCall.of(ref, snapshot)
        if (github == null || call == null) {
            finishDetails(snapshot, emptyMap(), message("details.no.github"))
            return
        }
        val result = if (early?.first == call) early.second.await().getOrThrow() else reads.read(ref.root.toNioPath(), call.args)
        val details = StackJson.parsePrDetails(result.stdout)
        val error = if (details.isEmpty()) result.errorText.lineSequence().firstOrNull { it.isNotBlank() }
            ?: message("details.failed") else null
        finishDetails(snapshot, details, error, if (error != null && result.needsLogin) Environment.loginHost(github) else null)
    }

    /** La lista de pilas en vez de las capas de la que se muestra. No cambia de rama. */
    fun showStackList() = setListShown(true)

    /** Desde la lista, otra vez las capas de la pila que se muestra. */
    fun openStack() = setListShown(false)

    private fun setListShown(shown: Boolean) {
        _state.update { current ->
            if (current is StackState.Loaded && (!shown || current.hasStackList)) current.copy(listShown = shown) else current
        }
    }

    private fun finishDetails(snapshot: StackSnapshot, details: Map<Int, PrDetails>, error: String?, loginHost: String? = null) {
        _state.update { current ->
            if (current is StackState.Loaded && current.snapshot == snapshot) {
                current.copy(
                    details = details.ifEmpty { current.details },
                    detailsLoading = false,
                    detailsError = error,
                    loginHost = loginHost,
                )
            } else {
                current
            }
        }
    }

    /**
     * Las capas activas de [snapshot] sin rama local. Si una sigue en un remoto, se toma la del
     * remoto elegido, despues la de `origin` y despues cualquiera.
     */
    private fun missingBranches(repository: GitRepository, snapshot: StackSnapshot): List<MissingBranch> {
        val branches = repository.branches
        val local = branches.localBranches.mapTo(HashSet()) { it.name }
        val preferred = preferredRemote(repository) ?: "origin"
        val remote = branches.remoteBranches
            .sortedBy { if (it.remote.name == preferred) 0 else 1 }
            .groupBy { it.nameForRemoteOperations }
            .mapValues { (_, candidates) -> candidates.first().name }
        return snapshot.missingBranches(local, remote)
    }

    private suspend fun repoRef(repository: GitRepository) = RepoRef(
        root = repository.root,
        name = repository.root.name,
        github = githubOf(repository),
        rebase = rebases.stoppedAt(repository),
    )

    /** Las pilas que gh-stack sigue en local, con lo que queda de sus ramas. */
    fun localStacks(repository: GitRepository): List<LocalStackEntry> {
        val file = StackFiles.stateFile(repository.root.toNioPath(), STACK_FILE) ?: return emptyList()
        val stacks = try {
            if (Files.isRegularFile(file)) StackJson.parseLocalStacks(Files.readString(file)) else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val branches = repository.branches
        val local = branches.localBranches.mapTo(HashSet()) { it.name }
        val remote = branches.remoteBranches.mapTo(HashSet()) { it.nameForRemoteOperations }
        return LocalStackEntry.all(stacks, local, remote)
    }

    internal fun preferredRemote(repository: GitRepository): String? =
        UpstackProjectSettings.getInstance(project).remote?.takeIf { name -> repository.remotes.any { it.name == name } }

    /**
     * El remoto donde estan las ramas de [snapshot]: el elegido, el que siguen sus capas,
     * `origin` o el primero. null si el repositorio no tiene remotos.
     */
    fun stackRemote(repository: GitRepository, snapshot: StackSnapshot): String? =
        preferredRemote(repository)
            ?: snapshot.layers.asReversed().firstNotNullOfOrNull { repository.getBranchTrackInfo(it.branch)?.remote?.name }
            ?: repository.remotes.firstOrNull { it.name == "origin" }?.name
            ?: repository.remotes.firstOrNull()?.name

    // ---------------------------------------------------------------- capas sin rama

    /**
     * Recrea las ramas de [missing] (ver [StackPlans.restoreLayers]). [forRemoval]: se recuperan
     * para sacarlas de la pila con `gh stack modify`; la ventana lo recuerda hasta que salgan.
     */
    fun restoreBranches(missing: List<MissingBranch>, repository: GitRepository? = repository(), forRemoval: Boolean = false): Job {
        val names = missing.joinToString(", ") { it.branch }
        return execute(
            Operation(
                title = message("op.restore", names),
                calls = StackPlans.restoreLayers(missing).calls,
                repository = repository,
                successMessage = if (forRemoval) null else message("op.restore.done", names),
                onSuccess = {
                    if (forRemoval && repository != null) {
                        _removals.update { it + (repository.root to it[repository.root].orEmpty() + missing.map(MissingBranch::branch)) }
                    }
                },
            )
        )
    }

    /** Ya no hace falta recordar que [branch] se va a sacar de la pila. */
    fun forgetRemoval(root: VirtualFile, branch: String) {
        _removals.update { all -> all[root]?.let { all + (root to it - branch) } ?: all }
    }

    /** Checkout con el de git4idea: smart checkout, dialogo de cambios locales, etc. */
    fun checkout(repository: GitRepository, branch: String, then: Runnable? = null) {
        GitBrancher.getInstance(project).checkout(branch, false, listOf(repository), then)
    }

    companion object {
        private const val REFRESH_DEBOUNCE_MS = 250L
        private const val STACK_FILE = "gh-stack"

        fun getInstance(project: Project): StackService = project.service()
    }
}

/**
 * Los avisos de git4idea y del repaso de cambios del IDE, registrados en plugin.xml. No crean el servicio: si la ventana
 * no se abrio nunca, no hay nada que refrescar.
 */
internal class GitEvents(private val project: Project) : GitRepositoryChangeListener, VcsRepositoryMappingListener, ChangeListListener {

    override fun repositoryChanged(repository: GitRepository) {
        project.getServiceIfCreated(StackService::class.java)?.onRepositoryChanged(repository)
    }

    override fun mappingChanged() {
        project.getServiceIfCreated(StackService::class.java)?.requestRefresh()
    }

    override fun changeListUpdateDone() {
        project.getServiceIfCreated(StackService::class.java)?.rebases?.onChangesUpdated()
    }
}
