package me.rerere.rikkahub.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import me.rerere.rikkahub.data.db.entity.SandboxWorkspaceMountEntity

class SandboxMountPathTest {
    @Test
    fun normalizesWorkspaceMountTarget() {
        assertEquals("/workspace", normalizeSandboxMountParentPath(" /workspace/ "))
        assertEquals(
            "/workspace/projects/Documents",
            normalizeSandboxMountTarget("/workspace//projects/", " Documents "),
        )
        assertEquals("projects/Documents", sandboxMountRelativePath("/workspace/projects/Documents"))
        assertEquals("", sandboxMountRelativePath("/workspace"))
    }

    @Test
    fun rejectsTargetsOutsideWorkspaceAndInvalidNames() {
        for ((parent, name) in listOf(
            "/root" to "Docs",
            "/workspace/../root" to "Docs",
            "/workspace" to "../Docs",
            "/workspace" to "a/b",
        )) {
            try {
                normalizeSandboxMountTarget(parent, name)
                fail("Expected $parent/$name to be rejected")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun addsStableNumberWhenFolderNameExists() {
        assertEquals("Docs", uniqueSandboxMountName("Docs", emptyList()))
        assertEquals("Docs 2", uniqueSandboxMountName("Docs", listOf("Docs")))
        assertEquals("Docs 3", uniqueSandboxMountName("Docs", listOf("Docs", "Docs 2")))
    }

    @Test
    fun detectsParentDirectoryContainingMount() {
        val target = "/workspace/projects/Documents"

        assertEquals(true, sandboxMountTargetIsDescendantOf(target, ""))
        assertEquals(true, sandboxMountTargetIsDescendantOf(target, "projects"))
        assertEquals(false, sandboxMountTargetIsDescendantOf(target, "projects/Documents"))
        assertEquals(false, sandboxMountTargetIsDescendantOf(target, "other"))
    }

    @Test
    fun resolvesMountedFileToExternalRelativePath() {
        val mount = mount("/workspace/mount")

        val resolved = resolveSandboxMount(listOf(mount), "mount/hello.txt")

        assertEquals("mount", resolved?.targetRelative)
        assertEquals("hello.txt", resolved?.relativePath)
    }

    @Test
    fun doesNotMatchAPathWithOnlyTheSamePrefix() {
        val mount = mount("/workspace/mount")

        assertNull(resolveSandboxMount(listOf(mount), "mount-old/hello.txt"))
    }

    @Test
    fun nestedMountUsesTheLongestMatchingTarget() {
        val outer = mount("/workspace/project")
        val inner = mount("/workspace/project/docs")

        val resolved = resolveSandboxMount(listOf(outer, inner), "project/docs/note.txt")

        assertEquals(inner, resolved?.mount)
        assertEquals("note.txt", resolved?.relativePath)
    }

    @Test
    fun rejectsMalformedMountTargetsInsteadOfFallingBack() {
        try {
            resolveSandboxMount(listOf(mount("/workspace/../private")), "hello.txt")
            fail("Expected malformed mount target to be rejected")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun skippedMountAllowsUnrelatedWorkspaceAndUploadCommands() {
        val skipped = listOf(skippedStatus("/workspace/Docs"))
        val probeCommand =
            "echo \"=== 读回工作区文件 ===\"; cat /workspace/_probe_test.txt; " +
                "echo \"=== 列举工作区 ===\"; ls -la /workspace/; " +
                "echo \"=== 只列举上传目录(不复制) ===\"; ls -la /upload/ 2>&1 | head -20; " +
                "echo \"===尝试读取上传zip的清单(不解压) ===\"; unzip -l /upload/Clevo-FastStartup-Kit-v1.0.zip 2>&1 | head -30"

        assertNull(findTouchedSkippedMount("", probeCommand, skipped))
        assertNull(findTouchedSkippedMount("", "cat /workspace/Docs-backup/note.txt", skipped))
        assertNull(findTouchedSkippedMount("", "echo \"hello Docs world\"", skipped))
    }

    @Test
    fun skippedMountDoesNotFalsePositiveOnBareCommandName() {
        val skipped = listOf(skippedStatus("/workspace/test"))

        assertNull(findTouchedSkippedMount("", "test -f /workspace/_probe_test.txt", skipped))
    }

    @Test
    fun skippedMountBlocksCwdAndDirectReferences() {
        val skipped = listOf(skippedStatus("/workspace/Docs"))

        assertNotNull(findTouchedSkippedMount("Docs", "ls", skipped))
        assertNotNull(findTouchedSkippedMount("Docs/sub", "pwd", skipped))
        assertNotNull(findTouchedSkippedMount("", "ls -la /workspace/Docs", skipped))
        assertNotNull(findTouchedSkippedMount("", "cat ./Docs/a.txt", skipped))
        assertNotNull(findTouchedSkippedMount("", "cd Docs && ls", skipped))
        assertNotNull(findTouchedSkippedMount("other", "cat ../Docs/a.txt", skipped))
        assertNotNull(findTouchedSkippedMount("", "echo hi >/workspace/Docs/out.txt", skipped))
        assertNotNull(findTouchedSkippedMount("", "tool --dir=/workspace/Docs/sub", skipped))
    }

    @Test
    fun skippedMountHandlesNestedAndSpacedTargets() {
        val nested = listOf(skippedStatus("/workspace/projects/Docs"))
        val spaced = listOf(skippedStatus("/workspace/My Docs"))

        assertNotNull(findTouchedSkippedMount("projects", "cat Docs/readme.md", nested))
        assertNull(findTouchedSkippedMount("", "ls projects", nested))
        assertNotNull(findTouchedSkippedMount("", "cat \"/workspace/My Docs/note.txt\"", spaced))
        assertNotNull(findTouchedSkippedMount("", "cat /workspace/My\\ Docs/note.txt", spaced))
    }

    @Test
    fun skippedMountFormatsClearReasonMessages() {
        val allFiles = skippedStatus("/workspace/Docs", SandboxMountIssueReason.MISSING_ALL_FILES_ACCESS)
        val folderPerm = skippedStatus("/workspace/Docs", SandboxMountIssueReason.MISSING_FOLDER_PERMISSION)
        val unavailable = skippedStatus("/workspace/Docs", SandboxMountIssueReason.SOURCE_UNAVAILABLE)

        assertTrue(formatSkippedMountError(allFiles).contains("All files access"))
        assertTrue(formatSkippedMountError(folderPerm).contains("re-authorize"))
        assertTrue(formatSkippedMountError(unavailable).contains("unavailable"))
        assertTrue(formatSkippedMountLabel(folderPerm).contains("/workspace/Docs"))
    }

    private fun skippedStatus(
        targetPath: String,
        issue: SandboxMountIssueReason = SandboxMountIssueReason.MISSING_ALL_FILES_ACCESS,
    ) = SandboxMountStatus(
        mount = mount(targetPath),
        issue = issue,
    )

    private fun mount(targetPath: String) = SandboxWorkspaceMountEntity(
        id = targetPath,
        workspaceId = "workspace",
        treeUri = "content://mount",
        sourcePath = "/storage/emulated/0/mount",
        targetPath = targetPath,
        createdAt = 0,
    )
}
