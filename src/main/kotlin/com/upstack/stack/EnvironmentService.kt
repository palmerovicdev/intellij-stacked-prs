package com.upstack.stack

import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.upstack.Notifier
import com.upstack.UpstackBundle.message
import com.upstack.gh.Environment
import com.upstack.gh.EnvironmentCheck
import com.upstack.gh.EnvironmentReport
import com.upstack.gh.GhCli
import com.upstack.gh.GhCommands
import com.upstack.gh.GhNotFoundException
import com.upstack.gh.GhOutputSink
import com.upstack.gh.GhResult
import com.upstack.gh.LoginPrompt
import com.upstack.gh.RemoteInfo
import com.upstack.gh.RepositoryEnvironment
import com.upstack.gh.StackExtension
import com.upstack.gh.VersionStatus
import com.upstack.settings.UpstackSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

/** Que `gh` hay, con que sesion y que gh-stack: mirarlo, entrar y actualizar la extension. */
class EnvironmentService internal constructor(private val project: Project, private val cs: CoroutineScope, private val service: StackService) {
    private val versionChecked = AtomicBoolean()

    /**
     * Que `gh` hay, con que sesion, que gh-stack y si el repositorio que se muestra admite pilas
     * (ver [EnvironmentCheck]). [ghPath]: la ruta escrita en los ajustes, aplicada o no. Solo
     * lee, y deja cada comando en el Log.
     */
    suspend fun check(ghPath: String = UpstackSettings.getInstance().ghPath): EnvironmentReport {
        val repository = service.repository()
        val remotes = repository?.let { repo ->
            RepositoryEnvironment(
                name = repo.root.name,
                remotes = repo.remotes.sortedBy { it.name }.map { remote ->
                    RemoteInfo(remote.name, remote.firstUrl.orEmpty(), remote.urls.firstNotNullOfOrNull(GitHubRepo::fromRemoteUrl))
                },
                github = service.githubOf(repo),
            )
        }
        return EnvironmentCheck.run(ghPath, repository?.root?.toNioPath() ?: HOME, remotes, service.log)
    }

    /**
     * `gh auth login --web` en [host], sin terminal: gh imprime el codigo de un solo uso y espera
     * a que se autorice en el navegador. [onPrompt] lo recibe en cuanto sale, desde el hilo que
     * lee el proceso. Cancelar la corrutina lo mata y no cambia la sesion.
     *
     * @throws GhNotFoundException si no hay `gh`.
     */
    suspend fun logIn(host: String, onPrompt: (LoginPrompt) -> Unit): GhResult {
        val printed = StringBuffer()
        var shown: LoginPrompt? = null
        val sink = object : GhOutputSink {
            override fun started(workDir: Path, command: String) = service.log.started(workDir, command)

            override fun output(text: String) {
                service.log.output(text)
                val prompt = Environment.parseLoginPrompt(printed.append(text).toString(), host)
                if (prompt != null && prompt != shown) {
                    shown = prompt
                    onPrompt(prompt)
                }
            }

            override fun finished(exitCode: Int) = service.log.finished(exitCode)
        }
        return GhCli.run(HOME, GhCommands.login(host), sink)
    }

    fun upgradeExtension(): Job = service.execute(
        Operation(
            title = message("op.upgrade"),
            calls = listOf(GhCall(GhCommands.upgradeExtension())),
            workDir = HOME,
            // `[stack]: upgraded from v0.1.0 to v0.1.1`, o que ya estaba al dia: lo dice gh.
            onOutput = { result -> Notifier.info(project, message("op.upgrade.done"), Notifier.html(result.stdout + result.stderr)) },
        )
    )

    /**
     * Una vez por sesion: si gh-stack no es la version de la que se leyeron el JSON y los codigos
     * de salida, se avisa, una vez por version, en vez de fallar mas tarde sin explicacion. Es
     * un aviso y no un bloqueo: todo sigue funcionando igual.
     */
    fun checkVersionOnce(workDir: Path) {
        if (!versionChecked.compareAndSet(false, true)) return
        cs.launch {
            val result = try {
                GhCli.run(workDir, GhCommands.stackVersion())
            } catch (_: GhNotFoundException) {
                return@launch
            }
            if (!result.ok) return@launch
            val extension = StackExtension(true, Environment.parseStackVersion(result.stdout))
            val status = extension.status
            val version = extension.version ?: UNREADABLE_VERSION
            val settings = UpstackSettings.getInstance()
            if (status == VersionStatus.KNOWN || settings.warnedStackVersion == version) return@launch
            settings.warnedStackVersion = version
            val text = when (status) {
                VersionStatus.OLDER -> message("version.older", version, StackExtension.REFERENCE)
                VersionStatus.NEWER -> message("version.newer", version, StackExtension.REFERENCE)
                else -> message("version.unreadable", StackExtension.REFERENCE)
            }
            val openSettings = Notifier.action(message("action.open.settings")) { StackWindows.getInstance(project).openSettings() }
            // Una mas nueva no se arregla actualizando.
            if (status == VersionStatus.NEWER) Notifier.warning(project, message("version.title"), text, openSettings)
            else Notifier.warning(
                project, message("version.title"), text,
                Notifier.action(message("action.upgrade.extension")) { upgradeExtension() },
                openSettings,
            )
        }
    }

    private companion object {
        const val UNREADABLE_VERSION = "?"

        /** Donde corre lo que no es de ningun repositorio: instalar la extension, iniciar sesion. */
        val HOME: Path get() = Path.of(System.getProperty("user.home"))
    }
}
