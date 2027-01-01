package com.upstack.ui.kit

import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.upstack.gh.GhCommands
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Container
import java.awt.Dialog
import java.awt.Dimension
import java.awt.FocusTraversalPolicy
import java.awt.Font
import java.awt.KeyboardFocusManager
import java.awt.Rectangle
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.Icon
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingUtilities

/**
 * Texto que se parte en lineas al ancho que le deja el dialogo, sin ensancharlo: el ancho lo
 * marcan los demas campos y el texto crece hacia abajo. Como un JBLabel copiable, se puede
 * seleccionar y copiar, y no es una parada de Tab.
 */
internal open class WrappingText(
    text: String = "",
    icon: Icon? = null,
    textFont: Font = JBFont.label(),
    textColor: Color = UIUtil.getLabelForeground(),
) : JPanel(BorderLayout(JBUI.scale(4), 0)) {

    private val area = object : JBTextArea(text) {
        // Sin ancho propio: la altura es la de las lineas que salen en el ancho que le dan.
        // Sin ancho todavia (<= 0, antes del primer reparto; con icono, negativo), partido daria una
        // linea por letra y el dialogo pediria miles de pixeles, que la plataforma corrige subiendolo
        // a lo alto de la pantalla. Una fila por linea del texto; el ancho real lo hace crecer despues.
        override fun getPreferredSize(): Dimension =
            if (width <= 0) Dimension(JBUI.scale(MIN_WIDTH), lineCount * rowHeight + insets.top + insets.bottom)
            else super.getPreferredSize().apply { width = JBUI.scale(MIN_WIDTH) }

        override fun getMinimumSize(): Dimension = preferredSize

        // Su cursor no se ve: no desplaza nada salvo al seleccionar su texto.
        override fun scrollRectToVisible(rect: Rectangle) {
            if (isFocusOwner) super.scrollRectToVisible(rect)
        }
    }

    var text: String
        get() = area.text
        set(value) {
            area.text = value
        }

    init {
        isOpaque = false
        area.apply {
            lineWrap = true
            wrapStyleWord = true
            isEditable = false
            isOpaque = false
            border = JBUI.Borders.empty()
            font = textFont
            foreground = textColor
            // Un area de texto se queda el Tab; asi, si tiene el foco, pasa al siguiente campo.
            setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, null)
            setFocusTraversalKeys(KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, null)
            // Otro ancho, otras lineas: si ya no caben, la ventana crece hacia abajo.
            addComponentListener(object : ComponentAdapter() {
                private var fittedWidth = -1
                override fun componentResized(e: ComponentEvent) {
                    if (width == fittedWidth) return
                    fittedWidth = width
                    fitWindow()
                }
            })
        }
        icon?.let { add(Mark(it), BorderLayout.WEST) }
        add(area, BorderLayout.CENTER)
        // El foco solo llega con el raton, para copiar.
        isFocusTraversalPolicyProvider = true
        focusTraversalPolicy = NoTabStops
    }

    private fun fitWindow() {
        revalidate()
        // Solo un dialogo crece. En una pestana del editor la ventana es la de la IDE: medirla entera por cada texto de
        // la pagina la frenaba, y nunca hay que cambiarle el tamano.
        val window = SwingUtilities.getWindowAncestor(this) as? Dialog ?: return
        val height = window.preferredSize.height
        if (height > window.height) window.setSize(window.width, height)
    }

    /** El icono, centrado en el ancho de los de la plataforma: el texto de las notas seguidas empieza en la misma columna. */
    private class Mark(icon: Icon) : JLabel(icon, CENTER) {
        init { verticalAlignment = TOP }
        override fun getPreferredSize(): Dimension = super.getPreferredSize().apply { width = maxOf(width, JBUI.scale(ICON_WIDTH)) }
    }

    private object NoTabStops : FocusTraversalPolicy() {
        override fun getComponentAfter(root: Container, component: Component): Component? = null
        override fun getComponentBefore(root: Container, component: Component): Component? = null
        override fun getFirstComponent(root: Container): Component? = null
        override fun getLastComponent(root: Container): Component? = null
        override fun getDefaultComponent(root: Container): Component? = null
    }

    private companion object {
        const val MIN_WIDTH = 80
        const val ICON_WIDTH = 16
    }
}

/**
 * La linea `$ gh ...` que acompana a cada dialogo: lo que se va a ejecutar, tal cual, para
 * poder repetirlo en la terminal. Se puede seleccionar y copiar.
 */
internal class CommandPreview : WrappingText(
    textFont = Font(Font.MONOSPACED, Font.PLAIN, JBFont.small().size),
    textColor = UIUtil.getContextHelpForeground(),
) {

    fun show(commands: List<List<String>>) = showLines(commands.map(GhCommands::display))

    /** Hasta dos comandos en una linea con `&&`; mas, uno por linea, en el orden en que se ejecutan. */
    fun showLines(lines: List<String>) {
        text = if (lines.size <= 2) lines.joinToString(" && ", prefix = "$ ") else lines.joinToString("\n") { "$ $it" }
    }
}
