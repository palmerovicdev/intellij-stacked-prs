package com.upstack.ui.kit

import com.intellij.icons.AllIcons
import com.intellij.openapi.ide.CopyPasteManager
import com.upstack.UpstackBundle.message
import java.awt.datatransfer.StringSelection
import javax.swing.AbstractButton
import javax.swing.Icon
import javax.swing.Timer

/** Puts text on the clipboard; what was pressed says so for a moment: "Copied", or a tick if it is only an icon. */
internal object Copying {
    private const val MILLIS = 1500
    private const val WHAT_IT_SAID = "upstack.copy.before"

    private class Said(val text: String, val icon: Icon?) { var timer: Timer? = null }

    fun copy(text: String, pressed: AbstractButton? = null) {
        CopyPasteManager.getInstance().setContents(StringSelection(text))
        if (pressed == null) return
        // A second click while it says "Copied" keeps what it said before the first one, and starts the moment again.
        val said = pressed.getClientProperty(WHAT_IT_SAID) as? Said ?: Said(pressed.text.orEmpty(), pressed.icon).also { pressed.putClientProperty(WHAT_IT_SAID, it) }
        if (said.text.isEmpty()) pressed.icon = AllIcons.Actions.Checked else pressed.text = message("checks.copied")
        said.timer?.stop()
        said.timer = Timer(MILLIS) {
            if (said.text.isEmpty()) pressed.icon = said.icon else pressed.text = said.text
            pressed.putClientProperty(WHAT_IT_SAID, null)
        }.apply { isRepeats = false; start() }
    }
}
