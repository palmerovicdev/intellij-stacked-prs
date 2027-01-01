package com.upstack.stack

import com.upstack.UpstackBundle.message
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.error.YAMLException
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.SequenceNode
import org.yaml.snakeyaml.nodes.Tag
import java.io.StringReader

/** How a question of a form is answered. */
sealed interface FormInput {
    /** [code]: the language what is written is in, when it is code. */
    data class Write(val lines: Boolean, val value: String, val placeholder: String, val code: String?) : FormInput

    /** [first]: the place of the one that is chosen from the start. */
    data class Choose(val options: List<String>, val several: Boolean, val first: Int?) : FormInput

    /** Each one with whether it has to be ticked. */
    data class Tick(val options: List<Pair<String, Boolean>>) : FormInput
}

sealed interface FormPart {
    /** Only to be read, in Markdown. */
    data class Text(val text: String) : FormPart
    data class Question(val label: String, val about: String, val required: Boolean, val how: FormInput) : FormPart
}

/** What was answered: what was written is one text, what was chosen or ticked, each of them. */
typealias FormAnswer = List<String>

/** A form of `.github/ISSUE_TEMPLATE`: what it asks for, and the text GitHub makes with the answers. */
data class IssueForm(
    val name: String, val about: String, val title: String, val labels: List<String>, val people: List<String>, val type: String?, val parts: List<FormPart>,
) {
    val questions: List<FormPart.Question> get() = parts.filterIsInstance<FormPart.Question>()

    /** The first question of [answers] that still lacks something, and what it is; null: it can be sent. */
    fun missing(answers: List<FormAnswer>): FormPart.Question? = questions.zip(answers).firstOrNull { (asks, answer) ->
        (asks.required && answer.all { it.isBlank() }) || (asks.how as? FormInput.Tick)?.options.orEmpty().any { (text, needed) -> needed && text !in answer }
    }?.first

    /** The description of the issue, as GitHub writes it. */
    fun written(answers: List<FormAnswer>): String = questions.zip(answers).joinToString("\n\n") { (asks, answer) -> "### ${asks.label}\n\n${said(asks.how, answer)}" }

    private fun said(how: FormInput, answer: FormAnswer): String = when {
        how is FormInput.Tick -> how.options.joinToString("\n") { (text, _) -> "- [${if (text in answer) "x" else " "}] $text" }
        answer.all { it.isBlank() } -> "_No response_"
        how is FormInput.Write && how.code != null -> "```${how.code}\n${answer.single()}\n```"
        else -> answer.joinToString(", ")
    }

    fun draft(answers: List<FormAnswer>): IssueDraft = IssueDraft(title, written(answers), labels, people, null, type)

    companion object {
        /** null when it is not a form that GitHub would show, or there is nothing here to read it with: GitHub still shows it. */
        fun parse(text: String): IssueForm? = try {
            Yaml(LoaderOptions()).compose(StringReader(text))?.let(::form)
        } catch (_: YAMLException) { null } catch (_: LinkageError) { null }

        private fun form(root: Node): IssueForm? {
            val parts = root["body"].items.mapNotNull(::part)
            if (parts.none { it is FormPart.Question }) return null
            return IssueForm(root["name"].text ?: return null, root["description"].text.orEmpty(), root["title"].text.orEmpty(), names(root["labels"]), names(root["assignees"]), root["type"].text, parts)
        }

        private operator fun Node?.get(key: String): Node? = (this as? MappingNode)?.value?.firstOrNull { (it.keyNode as? ScalarNode)?.value == key }?.valueNode
        private val Node?.items: List<Node> get() = (this as? SequenceNode)?.value.orEmpty()
        /** As it is written: `1.0` and `yes` are words here. */
        private val Node?.text: String? get() = (this as? ScalarNode)?.takeIf { it.tag != Tag.NULL }?.value
        private val Node?.isTrue: Boolean get() = text.equals("true", ignoreCase = true)

        /** A list, or the same with commas in one line. */
        private fun names(node: Node?): List<String> = (node.text?.split(",") ?: node.items.mapNotNull { it.text }).map { it.trim() }.filter { it.isNotEmpty() }

        private fun part(node: Node): FormPart? {
            val about = node["attributes"]
            fun said(key: String) = about[key].text.orEmpty()
            val how = when (val kind = node["type"].text) {
                "markdown" -> return FormPart.Text(said("value"))
                "input", "textarea" -> FormInput.Write(kind == "textarea", said("value"), said("placeholder"), about["render"].text)
                "dropdown" -> FormInput.Choose(about["options"].items.mapNotNull { it.text }, about["multiple"].isTrue, about["default"].text?.toIntOrNull())
                "checkboxes" -> FormInput.Tick(about["options"].items.mapNotNull { one -> one["label"].text?.let { it to one["required"].isTrue } })
                // Files go up from the page of the issue.
                else -> return null
            }
            return FormPart.Question(about["label"].text ?: return null, said("description"), node["validations"]["required"].isTrue, how)
        }
    }
}

/** What is said of [missing]. */
fun FormPart.Question.problem(): String = message("issue.form.missing", label)
