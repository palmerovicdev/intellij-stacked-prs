package com.upstack.ui.page

import com.intellij.icons.AllIcons
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.NamedColorUtil
import com.upstack.UpstackBundle.message
import com.upstack.ui.kit.Help
import com.upstack.ui.kit.WrappingText
import com.upstack.ui.kit.column
import com.upstack.ui.kit.ends
import com.upstack.ui.kit.iconLink
import com.upstack.ui.kit.textLink
import com.upstack.ui.kit.webLink
import javax.swing.JComponent

/** The last of the actions of a page: the page itself, on GitHub. */
internal fun onGitHub(url: String): JComponent = webLink(message("page.open.github"), url).apply { icon = AllIcons.Ide.External_link_arrow }

/** What changes the part [name] of the side of a page. */
internal fun gear(name: String, help: Help, action: (JComponent) -> Unit): JComponent =
    iconLink(AllIcons.General.GearPlain, message("page.side.edit", name), help, action)

/** A part of the side of a page: its name, what changes it and what it has, or [empty]. */
internal fun sideSection(title: String, gear: JComponent?, content: List<JComponent>, empty: String): JComponent = column(
    ends(WrappingText(title, textFont = JBFont.small().asBold(), textColor = NamedColorUtil.getInactiveTextColor()), gear),
    *(content.ifEmpty { listOfNotNull(empty.takeIf { it.isNotEmpty() }?.let { WrappingText(it, textFont = JBFont.small()) }) }).toTypedArray(),
).apply { border = JBUI.Borders.compound(JBUI.Borders.customLineBottom(com.intellij.ui.JBColor.border()), JBUI.Borders.emptyBottom(10)) }

/** *Details*: shows or hides the side of a page. */
internal fun sideToggle(folded: Boolean, help: String, toggle: () -> Unit): JComponent =
    textLink(message("page.side.details"), Help(help), if (folded) AllIcons.General.ArrowRight else AllIcons.General.ArrowDown, toggle)
