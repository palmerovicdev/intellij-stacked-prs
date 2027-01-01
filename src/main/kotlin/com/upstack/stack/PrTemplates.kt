package com.upstack.stack

import java.nio.file.Path

/** El issue de una capa en una plantilla: `#12`, su titulo y lo que su PR dice de el (`Closes #12`). */
data class TemplateIssue(val name: String, val title: String, val says: String)

/** Una plantilla de PR de Settings: su nombre y el titulo y la descripcion con que se rellena. */
data class PrTemplate(val name: String, val title: String, val body: String) {

    /**
     * El texto de la plantilla para [branch]: `{branch}` es el nombre de la rama y `{commits}`
     * lo que se propone de sus commits ([commits], vacio si no se sabe); `{issue}`, `{issue_title}` y
     * `{closes}`, lo de su issue ([issue]), vacios si no es para ninguno. Lo demas va tal cual.
     */
    fun render(branch: String, commits: String = "", issue: TemplateIssue? = null): PrText =
        PrText(fill(title, branch, commits, issue).trim(), fill(body, branch, commits, issue).trim())

    private fun fill(text: String, branch: String, commits: String, issue: TemplateIssue?) = text.replace(BRANCH, branch).replace(COMMITS, commits)
        .replace(ISSUE, issue?.name.orEmpty()).replace(ISSUE_TITLE, issue?.title.orEmpty()).replace(CLOSES, issue?.says.orEmpty())

    companion object {
        const val BRANCH = "{branch}"
        const val COMMITS = "{commits}"
        const val ISSUE = "{issue}"
        const val ISSUE_TITLE = "{issue_title}"
        const val CLOSES = "{closes}"
    }
}

/**
 * El Markdown de una capa: el texto de su PR en `.upstack/<rama>.md`, en la raiz del repositorio.
 * La primera linea `# ` es el titulo y lo que sigue, la descripcion.
 */
object PrFile {

    const val DIRECTORY = ".upstack"

    /** Donde esta el md de [branch] en el repositorio de [root]. Una rama no puede llevar `..`, asi que no sale de `.upstack`. */
    fun path(root: Path, branch: String): Path = root.resolve(DIRECTORY).resolve("$branch.md")

    /** La ruta como se ensena: relativa a la raiz del repositorio. */
    fun display(branch: String): String = "$DIRECTORY/$branch.md"

    fun parse(markdown: String): PrText {
        val lines = markdown.replace("\r\n", "\n").lines()
        val index = lines.indexOfFirst { it.isNotBlank() }
        // Un editor que quita los espacios del final deja `#` en vez de `# `: tambien es un titulo vacio.
        if (index < 0 || !(lines[index].startsWith("# ") || lines[index].trim() == "#")) return PrText("", markdown.trim())
        return PrText(lines[index].removePrefix("#").trim(), lines.drop(index + 1).joinToString("\n").trim())
    }

    fun format(text: PrText): String = buildString {
        append("# ").append(text.title).append('\n')
        if (text.body.isNotEmpty()) append('\n').append(text.body).append('\n')
    }
}
