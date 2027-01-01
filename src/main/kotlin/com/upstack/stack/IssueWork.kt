package com.upstack.stack

import com.upstack.gh.GhCommands
import com.upstack.gh.IssueCommands
import java.text.Normalizer

/** What a pull request says of an issue in its description. */
enum class Tie(internal val word: String) {
    /** `Closes #12`: GitHub closes it when the pull request gets in. */
    CLOSES("Closes"),

    /** `Part of #12`: only its link. */
    PART_OF("Part of"),
}

/** What the description of a pull request of [own] says of the issues, and how to say something else. */
class IssueTies(private val own: GitHubRepo) {
    /** `#12`, or `acme/api#12` when it is of another repository. */
    fun name(issue: Reference): String = if (issue.repo == own) "#${issue.number}" else "${issue.repo.owner}/${issue.repo.name}#${issue.number}"

    /** How it may be written: with its address, with the name of its repository, or alone. */
    private fun named(issue: Reference): String {
        val (host, owner, name) = with(issue.repo) { listOf(host, owner, name).map(Regex::escape) }
        return "(?:https://$host/$owner/$name/issues/|(?:$owner/$name)${if (issue.repo == own) "?" else ""}#)${issue.number}\\b"
    }

    /** Whether [body] closes it with its words. One tied by hand on GitHub is not in the text. */
    fun closes(body: String, issue: Reference): Boolean = Regex("\\b$CLOSING:?\\s+${named(issue)}", RegexOption.IGNORE_CASE).containsMatchIn(body)

    fun isPart(body: String, issue: Reference): Boolean = Regex("\\bpart of\\s+${named(issue)}", RegexOption.IGNORE_CASE).containsMatchIn(body)

    /** [body] with this [tie] to it and no other: what it said before of it goes, but for a sentence that names it. */
    fun tied(body: String, issue: Reference, tie: Tie?): String {
        val named = named(issue)
        // A line of its own, as the ones written from here.
        val line = Regex("^[ \\t]*(?:$CLOSING:?|part of)[ \\t]+$named[ \\t]*\\.?[ \\t]*(?:\\r?\\n|\\z)", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
        val rest = body.replace(line, "").replace(Regex("\\b$CLOSING:?\\s+($named)", RegexOption.IGNORE_CASE), "$1").trimEnd()
        if (tie == null) return rest
        val last = rest.lines().last().trim()
        return rest + (if (last.isEmpty()) "" else if (OWN_LINE.matches(last)) "\n" else "\n\n") + "${tie.word} ${name(issue)}"
    }

    /** The description [body] of the new pull request of [branch]. One that says by itself that it closes it, as a template can, is right. */
    fun written(body: String, all: List<TiedIssue>, branch: String, top: String): String = all.fold(body) { text, it ->
        val tie = it.tie(branch, top)
        if (tie == null || (it.fate == Fate.PartOf && closes(text, it.reference))) text else tied(text, it.reference, tie)
    }

    private companion object {
        const val CLOSING = "(?:close[sd]?|fix(?:e[sd])?|resolve[sd]?)"
        val OWN_LINE = Regex("^(?:closes|part of) \\S*#[0-9]+$", RegexOption.IGNORE_CASE)
    }
}

/** What closes an issue, among the layers of a stack. */
sealed interface Fate {
    /** The descriptions say nothing of it. */
    data object Nothing : Fate

    /** They name it, and it stays open. */
    data object PartOf : Fate

    /** The last layer, whichever it is. */
    data object WithStack : Fate
    data class WithLayer(val branch: String) : Fate
}

/** An issue of a publish. [branches]: the layers that are for it; with the whole stack, all of them are. */
data class TiedIssue(val id: String, val url: String, val title: String, val reference: Reference, val fate: Fate, val branches: List<String>) {
    /** What the pull request of [branch] says of it, when [top] is the last layer. */
    fun tie(branch: String, top: String): Tie? = when (fate) {
        Fate.Nothing -> null
        Fate.PartOf -> Tie.PART_OF.takeIf { branch in branches }
        Fate.WithStack -> if (branch == top) Tie.CLOSES else Tie.PART_OF
        is Fate.WithLayer -> if (branch == fate.branch) Tie.CLOSES else Tie.PART_OF.takeIf { branch in branches }
    }
}

/** What is proposed for the issues that are known of the layers that are published. */
object KnownIssues {
    /** [closing]: the open issues that the pull request of each branch closes, from the bottom. [order]: the layers, from the bottom. */
    fun of(closing: List<Pair<String, IssueLink>>, started: List<StartedIssue>, order: List<String>): List<TiedIssue> {
        val chosen = started.filter { one -> one.branches.any { it in order } }.associateBy { it.url }
        return (closing.map { it.second.url } + chosen.keys).distinct().mapNotNull { url ->
            val one = chosen[url]
            val link = closing.firstOrNull { it.second.url == url }?.second
            val closer = closing.lastOrNull { it.second.url == url }?.first
            val branches = order.filter { branch -> closing.any { it.first == branch && it.second.url == url } || branch in one?.branches.orEmpty() }
            val fate = when {
                one?.closes == CloseWith.STACK -> Fate.WithStack
                closer != null -> Fate.WithLayer(closer)
                one?.closes == CloseWith.LAYER -> Fate.WithLayer(branches.last())
                else -> Fate.PartOf
            }
            TiedIssue(link?.id.orEmpty(), url, link?.title ?: one?.title.orEmpty(), References.parse(url) ?: return@mapNotNull null, fate, branches)
        }
    }
}

/** A layer whose pull request exists. [closes]: the addresses of the issues it closes today. */
data class PublishedLayer(val branch: String, val number: Int, val url: String, val closes: List<String>)

/** A pull request that exists and says something else of its issues now. */
data class Rewrite(val layer: PublishedLayer, private val changes: List<Pair<TiedIssue, Tie?>>) {
    /** The commands, when its id is [id] and its description is [body] now. */
    fun calls(own: GitHubRepo, id: String, body: String): List<GhCall> {
        val ties = IssueTies(own)
        // Tied by hand on GitHub: its description does not say it, and changing it would not be enough.
        val (byHand, said) = changes.partition { (issue, tie) -> tie != Tie.CLOSES && !ties.closes(body, issue.reference) }
        val text = said.fold(body) { text, (issue, tie) -> ties.tied(text, issue.reference, tie) }
        return (if (text == body) emptyList() else listOf(edit(text))) + byHand.map { (issue) -> GhCall(IssueCommands.tie(own, issue.id, id, false)) }
    }

    fun edit(body: String): GhCall = GhCall(GhCommands.editBody(layer.url, body))

    companion object {
        /** The ones of [layers] that do not do what [all] say. */
        fun of(layers: List<PublishedLayer>, all: List<TiedIssue>, top: String): List<Rewrite> = layers.mapNotNull { layer ->
            val changes = all.map { it to it.tie(layer.branch, top) }.filter { (issue, tie) -> (tie == Tie.CLOSES) != (issue.url in layer.closes) }
            if (changes.isEmpty()) null else Rewrite(layer, changes)
        }

        /** The id and the description of each pull request, by its number: what [GhCommands.prBodies] answers. null: some is missing. */
        fun bodies(text: String, numbers: Collection<Int>): Map<Int, Pair<String, String>>? {
            val found = (parseJson(text) as? kotlinx.serialization.json.JsonObject)?.obj("data")?.obj("repository") ?: return null
            return numbers.associateWith { number ->
                val one = found.obj("pr$number") ?: return null
                (one.string("id") ?: return null) to one.string("body").orEmpty()
            }
        }
    }
}

/** What a merge does to the issues of a stack. [stay]: the open ones that wait for a pull request that does not get in now, with its number. */
data class OnMerge(val closes: List<IssueLink>, val stay: List<Pair<IssueLink, Int>>) {
    companion object {
        /** [included]: the pull requests that get in, among [all] the ones of the stack. */
        fun of(all: Collection<PrDetails>, included: Set<Int>): OnMerge {
            val open = all.filter { it.state == PrState.OPEN }.flatMap { pr -> pr.issues.filter { it.state.open }.map { it to pr.number } }.distinctBy { (issue, number) -> issue.url to number }
            val closes = open.filter { it.second in included }.map { it.first }.distinctBy { it.url }
            val closed = closes.mapTo(HashSet()) { it.url }
            return OnMerge(closes, open.filter { it.second !in included && it.first.url !in closed }.distinctBy { it.first.url })
        }
    }
}

object IssueBranches {
    /** The letters of the words of a name, without its kind and its number. */
    private const val NAME = 40

    /** The numbers that [branch] has as a whole word: `feat/stale-data-2506` may be for the issue 2506. */
    fun numbers(branch: String): List<Int> = branch.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length < 10 && it.isNotEmpty() && it.all { c -> c in '0'..'9' } }.map { it.toInt() }.filter { it > 0 }

    /** `fix/prices-round-up-2506`: the name proposed for the work on an issue. */
    fun propose(title: String, number: Int, prefix: String): String {
        val words = Normalizer.normalize(title, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        val name = StringBuilder()
        for (word in words) {
            if (name.isNotEmpty() && name.length + word.length >= NAME) break
            if (name.isNotEmpty()) name.append('-')
            name.append(word.take(NAME))
        }
        return "$prefix${name.ifEmpty { "issue" }}-$number"
    }

    /** `fix/` for a bug, and `feat/` for the rest. */
    fun prefix(type: String?): String = if (type.equals("bug", ignoreCase = true)) "fix/" else "feat/"
}

/** Why something is work on an issue, the best reason first. */
enum class WorkSource {
    /** It closes it when it gets in. */
    CLOSES,

    /** Started from here for it. */
    STARTED,

    /** Its text, or a comment of it, names the issue. */
    MENTIONS,

    /** GitHub has the branch tied to the issue. */
    LINKED,

    /** Only its name has the number. */
    GUESS,
}

/** A layer or a loose branch. [isHere]: the branch is in this repository. [place]: in its stack, from 1. */
data class WorkPiece(val branch: String, val pull: OpenPullRequest?, val source: WorkSource, val isHere: Boolean, val place: Int = 1)

/** The pieces of one stack, from the bottom up; or one alone. [base]: what they go over. [layers]: of the whole stack; null for what is in none. */
data class WorkGroup(val base: String, val layers: Int?, val pieces: List<WorkPiece>) {
    val merged: Int get() = pieces.count { it.pull?.state == PullRequestState.MERGED }

    /** The highest layer of it that closes the issue. */
    val closer: WorkPiece? get() = pieces.lastOrNull { it.source == WorkSource.CLOSES }
}

/** What is in the repository shown: its branches, its stacks and what was started from here. */
data class WorkHere(val repo: GitHubRepo, val branches: Set<String>, val stacks: List<LocalStack>, val started: List<StartedIssue>)

object IssueWork {
    /** Everything that is work on [issue], each thing once and with its best reason. The open ones first. [here] null: its repository is not open. */
    fun of(issue: Issue, here: WorkHere?): List<WorkGroup> {
        val url = issue.row.url
        val pieces = ArrayList<WorkPiece>()
        /** A branch of another repository may have the name of one of here. */
        fun isOurs(pull: OpenPullRequest?) = pull == null || (here != null && GitHubRepo.fromPullRequestUrl(pull.url) == here.repo)
        fun add(branch: String, pull: OpenPullRequest?, source: WorkSource) {
            val at = pieces.indexOfFirst { if (it.pull != null && pull != null) it.pull.url == pull.url else it.branch == branch && isOurs(it.pull) && isOurs(pull) }
            if (at < 0) pieces += WorkPiece(branch, pull, source, isOurs(pull) && here != null && branch in here.branches)
            else pieces[at] = pieces[at].let { it.copy(source = minOf(it.source, source), pull = it.pull ?: pull) }
        }
        issue.row.pulls.forEach { add(it.head, it, WorkSource.CLOSES) }
        issue.events.all.forEach { event -> event.pull?.let { add(it.head, it, if (event.main) WorkSource.CLOSES else WorkSource.MENTIONS) } }
        here?.started?.filter { it.url == url }?.flatMap { it.branches }?.filter { it in here.branches }?.forEach { add(it, null, WorkSource.STARTED) }
        issue.branches.forEach { add(it, null, WorkSource.LINKED) }
        if (here != null && References.parse(url)?.repo == here.repo) for (branch in here.branches) {
            val isOther = here.started.any { it.url != url && branch in it.branches }
            if (!isOther && issue.row.number in IssueBranches.numbers(branch)) add(branch, null, WorkSource.GUESS)
        }
        return grouped(pieces) { if (isOurs(it.pull)) here?.stacks.orEmpty() else emptyList() }
    }

    private fun grouped(pieces: List<WorkPiece>, stacksOf: (WorkPiece) -> List<LocalStack>): List<WorkGroup> = pieces.groupBy { piece ->
        // What tells a stack from another.
        stacksOf(piece).firstOrNull { piece.branch in it.branches } ?: piece.pull?.stack?.number ?: piece
    }.map { (key, some) ->
        val placed = some.map { piece ->
            piece.copy(place = if (key is LocalStack) key.branches.indexOf(piece.branch) + 1 else piece.pull?.stack?.position ?: 1)
        }.sortedBy { it.place }
        val first = placed.first()
        WorkGroup(if (key is LocalStack) key.trunk else first.pull?.base.orEmpty(), if (key is LocalStack) key.branches.size else first.pull?.stack?.size, placed)
    }.sortedWith(compareBy({ group -> group.pieces.all { it.pull != null && it.pull.state != PullRequestState.OPEN } }, { it.layers == null }))
}
