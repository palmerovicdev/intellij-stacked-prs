package com.upstack.stack

import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.html.GeneratingProvider
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.LinkMap
import org.intellij.markdown.parser.MarkdownParser
import java.net.URI

/**
 * A review comment as GitHub shows it: its Markdown (GitHub's flavour, read with the parser the
 * IDE ships, `org.intellij.markdown`) as HTML for a Swing text pane. Nothing is loaded from the
 * web: an image is a small chip with its alt text, else its file name (`…/pills/media.svg` →
 * "Media"), and raw HTML keeps only simple tags, without their attributes; the rest is dropped
 * and its text kept. Links keep their address when it is a web one.
 */
object ReviewMarkdown {

    /**
     * [body] as HTML, inside `<body>`. [repository]: the address of its repository on GitHub, to link `#123` and
     * `@someone` as GitHub does and to shorten the address of one of its pull requests to its number. [checks]: each box of
     * a task list is a link to `task:` and its place among them ([checks]), to tick it.
     */
    fun html(body: String, repository: String? = null, checks: Boolean = false): String {
        val text = body.replace("\r\n", "\n").trimEnd()
        val tree = parse(text)
        var check = 0
        // The task list boxes: the generator writes them as form fields (raw HTML ones were dropped already).
        // Its links keep their address only when it is a web one: not a path, `//host` or `#`.
        return HtmlGenerator(text, tree, Flavour, false).generateHtml()
            .replace(LINK) { if (isWeb(unescape(it.groupValues[1]))) it.value else "<a>" }
            .replace(CHECK_BOX) {
                val box = if (CHECKED.containsMatchIn(it.value)) "☑" else "☐"
                if (checks) "<a class=\"task\" href=\"$TASK${check++}\">$box</a> " else "$box "
            }
            .let { if (repository == null) it else references(it, repository.trimEnd('/')) }
    }

    private fun parse(text: String): ASTNode = MarkdownParser(Flavour, true, CancellationToken.NonCancellable).buildMarkdownTreeFromString(text as CharSequence)

    /** Where the mark of each check of [body] is, between its brackets, in the order [html] shows them. */
    internal fun checks(body: String): List<Int> {
        // As it is parsed there is no \r before a \n: each place is found again in the text as it is.
        val at = IntArray(body.length)
        var length = 0
        for (index in body.indices) if (body[index] != '\r' || body.getOrNull(index + 1) != '\n') at[length++] = index
        val text = body.replace("\r\n", "\n").trimEnd()
        val found = ArrayList<Int>()
        fun walk(node: ASTNode) {
            if (node.type == GFMTokenTypes.CHECK_BOX) text.indexOf('[', node.startOffset).takeIf { it in 0 until node.endOffset }?.let { found += at[it + 1] }
            node.children.forEach(::walk)
        }
        walk(parse(text))
        return found
    }

    /** Only in the text: not in the tags, in code nor inside another link. */
    private fun references(html: String, repository: String): String {
        val host = repository.split('/').take(3).joinToString("/")
        val page = Regex(Regex.escape(host) + """/([^/\s]+/[^/\s]+)/(?:pull|issues)/(\d+)""")
        val own = repository.removePrefix("$host/")
        var link = false
        var code = 0
        return PIECE.replace(html) { match ->
            val piece = match.value
            when {
                piece.startsWith("<") -> {
                    if (piece.startsWith("<a ") || piece == "<a>") link = true
                    if (piece == "</a>") link = false
                    if (CODE_TAG.containsMatchIn(piece)) code += if (piece.startsWith("</")) -1 else 1
                    piece
                }
                code > 0 -> piece
                link -> page.matchEntire(piece)?.destructured?.let { (of, number) -> if (of.equals(own, ignoreCase = true)) "#$number" else "$of#$number" } ?: piece
                else -> REFERENCE.replace(piece) {
                    val (of, number, other, login) = it.destructured
                    when {
                        login.isNotEmpty() -> "<a href=\"$host/$login\">@$login</a>"
                        of.isNotEmpty() -> "<a href=\"$host/$of/issues/$number\">${it.value}</a>"
                        else -> "<a href=\"$repository/issues/${number.ifEmpty { other }}\">${it.value}</a>"
                    }
                }
            }
        }
    }

    /** [body] as one line of plain text, without its Markdown: the start of a conversation in a list. */
    fun plain(body: String): String = unescape(
        html(body)
            .replace(BLOCK_TAG, " ")
            .replace(ANY_TAG, ""),
    ).replace(' ', ' ').replace(SPACES, " ").trim()

    /** The chip that stands for an image. */
    internal fun chip(text: String): String = "<span class=\"chip\">&nbsp;${escape(text)}&nbsp;</span>"

    private object Flavour : GFMFlavourDescriptor() {
        override fun createHtmlGeneratingProviders(linkMap: LinkMap, baseURI: URI?): Map<IElementType, GeneratingProvider> =
            super.createHtmlGeneratingProviders(linkMap, baseURI) + mapOf(
                MarkdownTokenTypes.HTML_TAG to RawHtml,
                MarkdownElementTypes.HTML_BLOCK to RawHtml,
                MarkdownElementTypes.IMAGE to Image,
            )
    }

    /** Raw HTML, inline or a block: simple tags stay, an image becomes a chip, anything else goes and its text stays. */
    private object RawHtml : GeneratingProvider {
        override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
            visitor.consumeHtml(sanitize(node.getTextInNode(text).toString()))
        }
    }

    /** `![alt](url)`: its alt text, else the name of its file. */
    private object Image : GeneratingProvider {
        override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
            val alt = find(node, MarkdownElementTypes.LINK_TEXT)?.getTextInNode(text)?.toString()?.removeSurrounding("[", "]")?.trim()
            val destination = find(node, MarkdownElementTypes.LINK_DESTINATION)?.getTextInNode(text)?.toString()
            visitor.consumeHtml(chip(alt?.takeIf { it.isNotEmpty() } ?: nameOf(destination) ?: IMAGE))
        }
    }

    private fun find(node: ASTNode, type: IElementType): ASTNode? =
        if (node.type == type) node else node.children.firstNotNullOfOrNull { find(it, type) }

    private fun sanitize(raw: String): String = buildString {
        var at = 0
        for (match in TAG.findAll(raw)) {
            append(escape(raw.substring(at, match.range.first)))
            append(tag(match))
            at = match.range.last + 1
        }
        append(escape(raw.substring(at)))
    }

    private fun tag(match: MatchResult): String {
        if (match.value.startsWith("<!--")) return ""
        val closing = match.groupValues[1] == "/"
        val name = match.groupValues[2].lowercase()
        val attributes = match.groupValues[3]
        return when {
            name == "img" -> if (closing) "" else chip(attribute(attributes, "alt")?.takeIf { it.isNotBlank() }?.trim() ?: nameOf(attribute(attributes, "src")) ?: IMAGE)
            name == "a" && closing -> "</a>"
            name == "a" -> attribute(attributes, "href")?.takeIf(::isWeb)?.let { "<a href=\"${escape(it)}\">" } ?: "<a>"
            name in KEPT -> if (closing) "</$name>" else "<$name>"
            else -> ""
        }
    }

    /** An address the browser may open: `http(s)://` or `mailto:`. */
    fun isWeb(address: String): Boolean = WEB.containsMatchIn(address.trim())

    private fun attribute(attributes: String, name: String): String? =
        Regex("""(?i)(?:^|\s)$name\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""").find(attributes)
            ?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }

    /** `…/icons/light/pills/media.svg?raw=true` → "Media". */
    private fun nameOf(url: String?): String? = url?.substringBefore('?')?.substringBefore('#')?.trimEnd('/')
        ?.substringAfterLast('/')?.substringBeforeLast('.')?.replace(Regex("[-_]+"), " ")?.trim()
        ?.takeIf { it.isNotEmpty() }?.replaceFirstChar { it.titlecase() }

    /** `<`, `>` and `"` as entities, and `&` unless it already starts one. */
    private fun escape(text: String): String = text.replace(LOOSE_AMPERSAND, "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun unescape(html: String): String = html
        .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        .replace(Regex("&#(\\d+);")) { it.groupValues[1].toIntOrNull()?.let(Character::toChars)?.concatToString() ?: it.value }
        .replace(Regex("&#[xX]([0-9a-fA-F]+);")) { it.groupValues[1].toIntOrNull(16)?.let(Character::toChars)?.concatToString() ?: it.value }
        .replace("&amp;", "&")

    private const val IMAGE = "Image"

    /** What the address of a check starts with. */
    internal const val TASK = "task:"
    private val PIECE = Regex("<[^>]*>|[^<]+")
    private val CODE_TAG = Regex("^</?(?:code|pre|kbd)\\b")
    private val REFERENCE = Regex("""(?<![\w/&#@.-])(?:([A-Za-z0-9][\w-]*/[\w.-]+)?#(\d{1,9})\b|GH-(\d{1,9})\b|@([A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?)(?![\w/@-]))""")
    private val CHECK_BOX = Regex("<input\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val CHECKED = Regex("\\schecked\\b", RegexOption.IGNORE_CASE)
    private val LINK = Regex("<a href=\"([^\"]*)\"[^>]*>")
    private val TAG = Regex("""<!--.*?-->|<(/?)([A-Za-z][A-Za-z0-9-]*)((?:[^>"']|"[^"]*"|'[^']*')*)>""", RegexOption.DOT_MATCHES_ALL)
    private val WEB = Regex("^(https?://|mailto:)", RegexOption.IGNORE_CASE)
    private val LOOSE_AMPERSAND = Regex("&(?!#?[A-Za-z0-9]+;)")
    private val KEPT = setOf(
        "b", "strong", "i", "em", "code", "kbd", "sub", "sup", "s", "del", "strike", "u", "mark", "br", "hr",
        "p", "ul", "ol", "li", "blockquote", "pre", "h1", "h2", "h3", "h4", "h5", "h6",
        "table", "thead", "tbody", "tr", "th", "td",
    )
    private val BLOCK_TAG = Regex("""</?(?:p|br|hr|li|ul|ol|pre|blockquote|h[1-6]|table|thead|tbody|tr|th|td|body)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val ANY_TAG = Regex("<[^>]*>")
    private val SPACES = Regex("\\s+")
}
