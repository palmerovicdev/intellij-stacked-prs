package com.upstack.ui.kit

import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.InlineBanner
import com.upstack.UpstackBundle.message
import java.awt.BorderLayout
import javax.swing.JPanel

/** The place of the one banner of a screen: what just happened, or went wrong, and what can be done next. */
internal class BannerSlot : JPanel(BorderLayout()) {
    class Option(val text: String, val run: () -> Unit)

    /** What it says now; null when there is none. */
    var text: String? = null
        private set

    /** Empty, it takes no room: not even the gap of who lays it out. */
    init { isOpaque = false; isVisible = false }

    /** [dismiss]: it can be taken away; false for what goes away by itself. An option takes it away too, as it was done. */
    fun show(text: String, status: EditorNotificationPanel.Status = EditorNotificationPanel.Status.Info, vararg options: Option, dismiss: Boolean = true) {
        this.text = text
        isVisible = true
        removeAll()
        add(InlineBanner(text, status).showCloseButton(false).apply {
            options.forEach { option -> addAction(option.text, null) { if (dismiss) clear(); option.run() } }
            if (dismiss) addAction(message("comments.banner.dismiss"), null) { clear() }
        })
        revalidate()
        repaint()
    }

    fun clear() {
        if (text == null) return
        text = null
        isVisible = false
        removeAll()
        revalidate()
        repaint()
    }
}
