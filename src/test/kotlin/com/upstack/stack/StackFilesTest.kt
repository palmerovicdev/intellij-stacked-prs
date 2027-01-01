package com.upstack.stack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

class StackFilesTest {
    @Test
    fun `shared state is preferred and legacy state remains available`() {
        val root = Files.createTempDirectory("upstack-worktree")
        try {
            val common = Files.createDirectories(root.resolve("main.git"))
            val admin = Files.createDirectories(common.resolve("worktrees/linked"))
            val linked = Files.createDirectories(root.resolve("linked"))
            Files.writeString(linked.resolve(".git"), "gitdir: $admin\n")
            Files.writeString(admin.resolve("commondir"), "../..\n")
            val legacy = Files.writeString(admin.resolve("gh-stack"), "legacy")
            assertEquals(legacy, StackFiles.stateFile(linked, "gh-stack"))
            val shared = Files.writeString(common.resolve("gh-stack"), "shared")
            assertEquals(shared, StackFiles.stateFile(linked, "gh-stack"))
            val rebase = Files.writeString(common.resolve("gh-stack-rebase-state"), "{}")
            assertEquals(rebase, StackFiles.stateFile(linked, "gh-stack-rebase-state"))
            assertNull(StackFiles.stateFile(root, "gh-stack"))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `the branches of the other worktrees, also the one a rebase of theirs moves`() {
        val root = Files.createTempDirectory("upstack-worktree")
        try {
            val common = Files.createDirectories(root.resolve("main/.git"))
            Files.writeString(common.resolve("HEAD"), "ref: refs/heads/feat/main\n")
            val linked = Files.createDirectories(root.resolve("linked"))
            val own = Files.createDirectories(common.resolve("worktrees/linked"))
            Files.writeString(linked.resolve(".git"), "gitdir: $own\n")
            Files.writeString(own.resolve("commondir"), "../..\n")
            Files.writeString(own.resolve("HEAD"), "ref: refs/heads/feat/linked\n")
            val rebasing = Files.createDirectories(common.resolve("worktrees/rebasing/rebase-merge"))
            Files.writeString(rebasing.resolve("head-name"), "refs/heads/feat/moved\n")
            Files.writeString(rebasing.resolveSibling("HEAD"), "6ef805d5\n")

            assertEquals(setOf("feat/main", "feat/moved"), StackFiles.checkedOutElsewhere(linked))
            assertEquals(setOf("feat/linked", "feat/moved"), StackFiles.checkedOutElsewhere(root.resolve("main")))
            assertEquals(emptySet<String>(), StackFiles.checkedOutElsewhere(root))
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
