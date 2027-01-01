package com.upstack.ui.issues

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBRadioButton
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.stack.FormAnswer
import com.upstack.stack.FormInput
import com.upstack.stack.FormPart
import com.upstack.stack.GitHubRepo
import com.upstack.stack.IssueDraft
import com.upstack.stack.IssueForm
import com.upstack.stack.problem
import com.upstack.ui.kit.Column
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.column
import com.upstack.ui.kit.textLabel
import com.upstack.ui.page.MarkdownComposer
import com.upstack.ui.page.MarkdownView
import javax.swing.ButtonGroup
import javax.swing.JComponent
import javax.swing.ScrollPaneConstants

/** What a [form] of the repository asks for. What it makes is the text of the new issue, which is seen before it is created. */
internal class IssueFormDialog(project: Project, repo: GitHubRepo, private val form: IssueForm) : DialogWrapper(project) {
    /** What answers a question: [component] is where it is written, and [answer] what is there. */
    internal class Input(val component: JComponent, val focus: JComponent, val answer: () -> FormAnswer)

    private val web = with(repo) { "https://$host/$owner/$name" }
    internal val inputs: List<Input> = form.questions.map(::input)
    val draft: IssueDraft get() = form.draft(inputs.map { it.answer() })

    init {
        title = form.name
        setOKButtonText(message("issue.form.ok"))
        okAction.putValue(javax.swing.Action.SHORT_DESCRIPTION, Help(message("help.issue.form.ok")).html)
        init()
    }

    private fun input(asks: FormPart.Question): Input = when (val how = asks.how) {
        is FormInput.Write -> if (how.lines) MarkdownComposer(how.placeholder, web, how.value).let { Input(it, it.area) { listOf(it.text.trim()) } }
        else JBTextField(how.value).let { field -> field.emptyText.text = how.placeholder; Input(field, field) { listOf(field.text.trim()) } }
        is FormInput.Choose -> how.options.mapIndexed<String, javax.swing.JToggleButton> { at, text -> if (how.several) JBCheckBox(text, at == how.first) else JBRadioButton(text, at == how.first) }.let { all ->
            if (!how.several) ButtonGroup().apply { all.forEach(::add) }
            Input(column(*all.toTypedArray<JComponent>(), gap = 2), all.firstOrNull() ?: textLabel("")) { all.filter { it.isSelected }.map { it.text } }
        }
        is FormInput.Tick -> how.options.map { (text, needed) -> text to JBCheckBox(if (needed) "$text *" else text) }.let { all ->
            Input(column(*all.map { it.second }.toTypedArray(), gap = 2), all.firstOrNull()?.second ?: textLabel("")) { all.filter { it.second.isSelected }.map { it.first } }
        }
    }.also { it.focus.accessibleContext.accessibleName = asks.label }

    public override fun doValidate(): ValidationInfo? = form.missing(inputs.map { it.answer() })?.let { ValidationInfo(it.problem(), inputs[form.questions.indexOf(it)].focus) }
    override fun getPreferredFocusedComponent(): JComponent = inputs.first().focus
    override fun getDimensionServiceKey(): String = "upstack.issue.form"

    override fun createCenterPanel(): JComponent {
        val answers = inputs.iterator()
        val parts = form.parts.map<FormPart, JComponent> { part -> when (part) {
            is FormPart.Text -> MarkdownView(part.text, web)
            is FormPart.Question -> column(*listOfNotNull<JComponent>(
                WrappingText(part.label + if (part.required) " *" else "", textFont = JBFont.label().asBold()),
                part.about.takeIf { it.isNotBlank() }?.let { MarkdownView(it, web) },
                answers.next().component,
            ).toTypedArray(), gap = 4)
        } }
        val all = Column().apply {
            border = JBUI.Borders.emptyRight(12)
            add(column(*parts.toTypedArray<JComponent>(), gap = 14))
        }
        return JBScrollPane(all, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER).apply {
            border = JBUI.Borders.empty()
            preferredSize = JBUI.size(620, 480)
        }
    }
}
