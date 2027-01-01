package com.upstack.ui.kit

import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.EditorTextField
import javax.swing.event.DocumentEvent
import javax.swing.text.JTextComponent

/** What it shows changed: it grows if it does not fit, and never shrinks. */
internal fun DialogWrapper.growToFit() {
    val window = window ?: return
    if (window.isVisible && window.preferredSize.let { it.height > window.height || it.width > window.width }) pack()
}

internal fun JTextComponent.onChange(block: () -> Unit) {
    document.addDocumentListener(object : DocumentAdapter() {
        override fun textChanged(e: DocumentEvent) = block()
    })
}

internal fun EditorTextField.onChange(block: () -> Unit) {
    addDocumentListener(object : DocumentListener {
        override fun documentChanged(event: com.intellij.openapi.editor.event.DocumentEvent) = block()
    })
}
