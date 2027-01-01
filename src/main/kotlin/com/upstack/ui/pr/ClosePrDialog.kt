package com.upstack.ui.pr

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCommands
import com.upstack.ui.kit.CommandPreview
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.onChange
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JPanel

/** *Close Pull Request…*: the confirmation, with an optional comment. */
internal class ClosePrDialog(project: Project, private val url: String, number: Int) : DialogWrapper(project) {
    internal val area = JBTextArea(5, 50).apply {
        lineWrap = true
        wrapStyleWord = true
        emptyText.text = message("close.pr.comment.placeholder")
    }
    private val preview = CommandPreview()

    val comment: String get() = area.text.trim()

    init {
        title = message("close.pr.title", number.toString())
        setOKButtonText(message("close.pr.ok"))
        init()
        area.onChange(::update)
        update()
    }

    private fun update() {
        preview.show(listOf(GhCommands.closePr(url, if (comment.isEmpty()) null else "…")))
    }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout(0, JBUI.scale(8))).apply {
        add(WrappingText(message("close.pr.intro")), BorderLayout.NORTH)
        add(JBScrollPane(area), BorderLayout.CENTER)
        add(preview, BorderLayout.SOUTH)
    }

    override fun getPreferredFocusedComponent(): JComponent = area
}
