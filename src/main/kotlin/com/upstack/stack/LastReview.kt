package com.upstack.stack

import com.upstack.UpstackBundle.message
import com.upstack.gh.GhCommands
import com.upstack.gh.GhResult
import kotlinx.serialization.json.JsonObject
import java.time.Instant

/** The last review of whoever looks: [commit] was the last one there was. */
data class LastReview(val commit: String, val at: Instant) {
    companion object {
        internal fun of(pull: JsonObject): LastReview? = pull.nodes("reviews")
            .filter { it.bool("viewerDidAuthor") == true && isReview(it) }
            .mapNotNull { review ->
                val commit = review.obj("commit")?.string("oid")?.takeIf(ReviewDiff::isCommitId) ?: return@mapNotNull null
                LastReview(commit, review.instant("submittedAt") ?: return@mapNotNull null)
            }.maxByOrNull { it.at }

        /** GitHub makes a review of each answer to a conversation: only what was said by itself is one. */
        private fun isReview(review: JsonObject): Boolean = when (review.string("state")) {
            "APPROVED", "CHANGES_REQUESTED", "DISMISSED" -> true
            "COMMENTED" -> !review.string("body").isNullOrBlank() || review.nodes("comments").any { it.obj("replyTo") == null }
            else -> false
        }
    }
}

sealed interface NewerRead {
    data class Success(val files: List<ReviewFile>) : NewerRead
    data class Failure(val message: String) : NewerRead
}

/**
 * Which files of a pull request are not as they were in a review, each compared with itself: the branch may have been
 * rebased, and then neither commit comes from the other.
 */
object NewerFiles {
    suspend fun read(repo: GitHubRepo, reviewed: String, head: String, files: List<ReviewFile>, run: suspend (List<String>) -> GhResult): NewerRead {
        if (reviewed == head) return NewerRead.Success(emptyList())
        val newer = mutableListOf<ReviewFile>()
        for (some in files.chunked(AT_ONCE)) {
            val result = run(GhCommands.blobIds(repo, reviewed, objects(some, reviewed, head)))
            if (!result.ok) return NewerRead.Failure(result.errorText)
            val ids = ids(result.stdout, some.size * 3) ?: return NewerRead.Failure(message("changes.new.gone"))
            newer += some.withIndex().mapNotNull { (at, file) -> compared(file, ids[at * 3], ids[at * 3 + 1], ids[at * 3 + 2]) }
        }
        return NewerRead.Success(newer)
    }

    /** Three of each file: as it was, as it is and, for one that moved, as it was in its old place. */
    internal fun objects(files: List<ReviewFile>, reviewed: String, head: String): List<ReviewBlob> =
        files.flatMap { listOf(ReviewBlob(it.path, reviewed), ReviewBlob(it.path, head), ReviewBlob(it.oldPath ?: it.path, reviewed)) }

    /** null when the commit itself is not there: every file would look as added since. */
    private fun ids(text: String, count: Int): List<String?>? {
        val repository = (parseJson(text) as? JsonObject)?.obj("data")?.obj("repository") ?: return null
        repository.obj("reviewed")?.string("oid") ?: return null
        return (0 until count).map { repository.obj("f$it")?.string("oid") }
    }

    /** null: it is the same. */
    internal fun compared(file: ReviewFile, then: String?, now: String?, moved: String?): ReviewFile? {
        val wasMoved = then == null && moved != null
        val before = if (wasMoved) moved else then
        if (before == now && !wasMoved) return null
        val status = when {
            before == null -> "added"
            now == null -> "removed"
            wasMoved -> "renamed"
            else -> "modified"
        }
        return ReviewFile(if (before == null) null else if (wasMoved) file.oldPath else file.path, if (now == null) null else file.path, status)
    }

    private const val AT_ONCE = 50
}
