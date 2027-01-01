package com.upstack.stack

import com.upstack.gh.GhResult
import com.upstack.gh.Tool
import git4idea.repo.GitRepository
import org.jetbrains.annotations.Nls
import java.nio.file.Path

/**
 * Una invocacion de `gh` (o de `git`, ver [Tool]). [acceptsRemote]: el comando admite
 * `--remote` (submit, sync, rebase).
 */
data class GhCall(val args: List<String>, val acceptsRemote: Boolean = false, val tool: Tool = Tool.GH)

/** Una operacion de escritura: uno o varios comandos en orden; el primero que falla corta. */
class Operation(
    val title: @Nls String,
    val calls: List<GhCall>,
    /** null: el repositorio que muestra la ventana. */
    val repository: GitRepository? = null,
    /** Para PRs de un repositorio que no esta abierto en el proyecto. */
    val workDir: Path? = null,
    val successMessage: @Nls String? = null,
    val onSuccess: (suspend () -> Unit)? = null,
    /** Tras [onSuccess], con lo que devolvio la ultima llamada: para avisar segun lo que dijo gh. */
    val onOutput: (suspend (GhResult) -> Unit)? = null,
    /** Trata un fallo concreto; true si ya se aviso al usuario y sobra el aviso generico. */
    val onFailure: ((GhResult) -> Boolean)? = null,
    /**
     * Lo que hay que ejecutar si la secuencia se corta, segun cuantas llamadas terminaron bien
     * (ver [Plan]). Corre siempre, tambien al cancelar.
     */
    val cleanup: (completed: Int) -> List<GhCall> = { emptyList() },
    /** false: it only changes things on GitHub. The files are not saved before, nor the repository read again after. */
    val local: Boolean = true,
    /** With another operation running it takes its turn, instead of being refused. */
    val waits: Boolean = false,
    /** What runs after [calls], made from what the last one answered: nothing else is written in between. */
    val then: ((GhResult) -> List<GhCall>)? = null,
)

/** How a write on GitHub asked from a view ended. */
sealed interface WriteOutcome {
    /** GitHub took it. */
    data object Done : WriteOutcome

    /** gh refused it (no write access, something that no longer exists…): [error] is what it said. */
    data class Refused(val error: String) : WriteOutcome

    /** It did not run: another operation was running, or there is no gh. A notification says which. */
    data object NotRun : WriteOutcome
}
