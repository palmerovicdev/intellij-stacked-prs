package com.upstack.stack

import java.time.LocalDate

/** What a filter can be. [about]: what it says besides, as the title of a project by its number. */
data class FilterValue(val value: String, val about: String = "", val color: String = "")

/** A way to go on with what is being written. [shown]: what it adds; [text]: the whole search with it. */
data class Completion(val shown: String, val text: String, val about: String = "", val color: String = "")

/**
 * The words of a search of issues, in the language of GitHub: `slow label:"good first" -author:ana`. The search is the
 * only place where filters are: who shows one reads it from there, and who chooses one writes it there.
 *
 * Asked to GitHub one by one: with a filter it does not know, neither `x:y` nor `-x:y` finds anything.
 */
object IssueSearch {
    /** The ones whose value is a person. */
    val PEOPLE = setOf("author", "assignee", "mentions", "commenter", "involves")
    val DATES = setOf("created", "updated", "closed")
    val NUMBERS = setOf("comments", "reactions", "interactions")
    /** The ones whose value is another issue. */
    val ISSUES = setOf("parent-issue", "sub-issue", "blocked-by", "blocking")
    /** The ones that take several values with commas: any of them will do. */
    private val SEVERAL = setOf("label", "type")
    const val FIELD = "field."

    /** The ones that say something of an issue: these are offered. */
    val FILTERS: List<String> = (PEOPLE + DATES + NUMBERS + ISSUES +
        listOf("category", "has", "in", "is", "label", "linked", "milestone", "no", "project", "reason", "sort", "state", "status", "team", "type")).sorted()

    /** Also in the language of GitHub, but the same for every issue of a repository, or of pull requests. */
    private val OTHERS = setOf("archived", "language", "org", "repo", "user", "base", "draft", "head", "merged", "review", "review-involves", "review-requested",
        "reviewed-by", "team-review-requested", "user-review-requested", "http", "https")

    private val PARTS = listOf("label", "milestone", "assignee", "type", "status", "project", "parent-issue", "sub-issue", "blocked-by")
    private val REACTIONS = listOf("+1", "-1", "smile", "tada", "heart", "thinking_face", "rocket", "eyes")

    /** The values that are the same everywhere. */
    private val VALUES: Map<String, List<String>> = mapOf(
        "is" to listOf("open", "closed", "blocked", "blocking", "locked", "unlocked"),
        "state" to listOf("open", "closed"),
        "category" to listOf("backlog", "planned", "started", "completed", "not-planned", "duplicate"),
        "reason" to listOf("completed", "not-planned", "duplicate", "reopened"),
        "has" to PARTS + "blocking", "no" to PARTS, "linked" to listOf("pr"), "in" to listOf("title", "body", "comments"),
        "sort" to listOf("relevance") + (listOf("created", "updated", "comments", "interactions", "reactions") + REACTIONS.map { "reactions-$it" }).flatMap { listOf("$it-desc", "$it-asc") },
    ) + NUMBERS.associateWith { listOf("0", ">0", ">=5", ">10", "1..10") }

    /** `field."target date"` has its name in quotes. */
    private val FILTER = Regex("-?(\\p{L}[\\p{L}\\p{N}._-]*(?:\"[^\"]*\")?):(.*)", RegexOption.DOT_MATCHES_ALL)

    /** The days one looks for, as GitHub writes them. */
    fun dates(today: LocalDate): List<FilterValue> = listOf("today" to today, "week" to today.minusDays(7), "month" to today.minusDays(30), "quarter" to today.minusDays(90),
        "year" to today.minusYears(1)).map { (name, day) -> FilterValue(">=$day", name) } + FilterValue("<${today.minusYears(1)}", "older")

    /** The words as they were written: what is in quotes or in parentheses is one. */
    fun words(text: String): List<String> {
        val words = ArrayList<String>()
        var from = -1
        var quoted = false
        var deep = 0
        for ((at, letter) in text.withIndex()) {
            if (letter.isWhitespace() && !quoted && deep == 0) {
                if (from >= 0) words += text.substring(from, at)
                from = -1
                continue
            }
            if (from < 0) from = at
            when {
                letter == '"' -> quoted = !quoted
                quoted -> Unit
                letter == '(' -> deep++
                letter == ')' -> deep = maxOf(0, deep - 1)
            }
        }
        if (from >= 0) words += text.substring(from)
        return words
    }

    /** `label` and `bug` of `-Label:bug`; null for a plain word. */
    private fun filter(word: String): Pair<String, String>? =
        FILTER.matchEntire(word)?.destructured?.let { (name, value) -> name.replace("\"", "").lowercase() to value }

    private fun isKnown(name: String): Boolean = name in FILTERS || name in OTHERS || name.startsWith(FIELD)

    fun has(text: String, name: String): Boolean = words(text).any { filter(it)?.first == name }

    /** [text] to be put after other words. With an OR it goes in parentheses: without them GitHub would look in every repository. */
    fun within(text: String): String {
        val words = words(text)
        if (words.none { it.equals("OR", ignoreCase = true) }) return text
        val (sort, rest) = words.partition { filter(it)?.first == "sort" }
        return (listOf(rest.joinToString(" ", "(", ")")) + sort).joinToString(" ")
    }

    /** What [before] found still has the filters of [now]: it has no new one. The order is not one. */
    fun narrows(before: String, now: String): Boolean {
        fun filters(text: String) = words(text).filter { word -> word.startsWith("(") || filter(word)?.let { it.first != "sort" } == true }
        return filters(before).containsAll(filters(now))
    }

    /** The filters that GitHub does not know. `error:`, without a value, is a word for it too. */
    fun unknown(text: String): List<String> =
        words(text).mapNotNull(::filter).filter { (name, value) -> value.isNotEmpty() && !isKnown(name) }.map { it.first }.distinct()

    /** [text] with the filters that do not exist as plain text. */
    fun quoted(text: String): String {
        val unknown = unknown(text)
        return words(text).joinToString(" ") { if (filter(it)?.first in unknown) "\"${it.removePrefix("-").replace("\"", "")}\"" else it }
    }

    private fun quote(value: String): String = if (value.any(Char::isWhitespace)) "\"$value\"" else value

    /** `label:"good first"`, or `field."target date":2027-01-01`. */
    fun word(name: String, value: String): String =
        (if (name.startsWith(FIELD)) FIELD + quote(name.removePrefix(FIELD)) else name) + ":" + quote(value)

    private fun says(word: String, name: String): Boolean = !word.startsWith("-") && (filter(word)?.first == name || word.equals("no:$name", ignoreCase = true))

    /** What [text] says of [name]: `label:bug`, or `no:label`. Not what it leaves out. */
    fun wordsOf(text: String, name: String): List<String> = words(text).filter { says(it, name) }

    /** The value of a word, without quotes: `good first` of `label:"good first"`. */
    fun valueOf(word: String): String = filter(word)?.second.orEmpty().replace("\"", "")

    /** [text] with [word] in the place of what it said of [name]; null: without it. */
    fun with(text: String, name: String, word: String?): String = (words(text).filterNot { says(it, name) } + listOfNotNull(word)).joinToString(" ")

    /** [text] with [word], or without it if it was there. */
    fun toggled(text: String, word: String): String = words(text).let { if (word in it) it - word else it + word }.joinToString(" ")

    /** Where the word that is being written at the end starts: after a space or a parenthesis that are not in quotes. */
    private fun startOfLast(text: String): Int {
        var start = 0
        var quoted = false
        for ((at, letter) in text.withIndex()) {
            if (letter == '"') quoted = !quoted
            if (!quoted && (letter.isWhitespace() || letter == '(')) start = at + 1
        }
        return start
    }

    /** The filter whose value is being written at the end. */
    fun asksFor(text: String): String? = filter(text.substring(startOfLast(text)))?.first

    /** A filter without its value yet: GitHub would look for another thing. */
    fun isHalf(text: String): Boolean = filter(text.substring(startOfLast(text)))?.let { (name, value) -> isKnown(name) && value.trim('"', '>', '<', '=').isEmpty() } == true

    /**
     * How what is being written at the end can go on. [known]: the values that a filter has in this repository; the ones
     * of `field.` are the names of its fields. [all]: also with nothing written yet.
     */
    fun completions(text: String, all: Boolean = false, known: (String) -> List<FilterValue>): List<Completion> {
        val start = startOfLast(text)
        val word = text.substring(start)
        val before = text.substring(0, start)
        val minus = if (word.startsWith("-")) "-" else ""
        val typed = word.removePrefix("-")
        val filter = filter(word)
        if (filter == null) {
            if (typed.startsWith("\"") || ')' in typed || typed.length < 2 && !all) return emptyList()
            val fields = if (typed.startsWith("fi", ignoreCase = true) || typed.isEmpty()) known(FIELD) else emptyList()
            val names = FILTERS.map { it to "" } + fields.map { word(FIELD + it.value, "").dropLast(1) to it.about }
            return names.filter { it.first.replace("\"", "").startsWith(typed.replace("\"", ""), ignoreCase = true) }.map { (name, about) -> Completion("$name:", "$before$minus$name:", about) } +
                listOf("AND", "OR", "NOT").filter { typed.isNotEmpty() && minus.isEmpty() && before.isNotBlank() && it.startsWith(typed) && it != typed }.map { Completion(it, "$before$it ") }
        }
        val (name, value) = filter
        val head = word.substring(0, word.length - value.length)
        // `label:bug,do`: the ones before stay.
        val several = if (name in SEVERAL) value.lastIndexOf(',') + 1 else 0
        val last = value.substring(several).replace("\"", "")
        val chosen = value.substring(0, several).split(',').map { it.trim('"').lowercase() }
        return (VALUES[name].orEmpty().map { FilterValue(it) } + known(name))
            .filter { (it.value.contains(last, ignoreCase = true) || it.about.contains(last, ignoreCase = true)) && !it.value.equals(last, ignoreCase = true) && it.value.lowercase() !in chosen }
            .map { Completion(it.value, "$before$head${value.substring(0, several)}${quote(it.value)} ", it.about, it.color) }
    }

    /** It has every plain word of [text]: what stays in sight until GitHub answers. */
    fun keeps(text: String, number: Int, title: String): Boolean = words(text).filter { filter(it) == null }.map { it.trim('"', '(', ')') }
        .all { title.contains(it, ignoreCase = true) || it.removePrefix("#") == number.toString() }
}
