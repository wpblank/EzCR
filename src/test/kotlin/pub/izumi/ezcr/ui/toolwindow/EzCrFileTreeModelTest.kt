package pub.izumi.ezcr.ui.toolwindow

import pub.izumi.ezcr.model.ReviewBaseline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.FileChangeType
import pub.izumi.ezcr.model.FileReviewSnapshot
import pub.izumi.ezcr.model.LineDiffState
import pub.izumi.ezcr.model.UiLanguage
import javax.swing.tree.DefaultMutableTreeNode

class EzCrFileTreeModelTest {

    @Test
    fun `empty snapshot list produces empty root node`() {
        val root = EzCrFileTreeBuilder.buildRoot(emptyList())
        assertEquals(EzCrTreeNodeData.RootNode, root.userObject)
        assertEquals(0, root.childCount)
        assertTrue(EzCrFileTreeBuilder.collectAllDirectoryKeys(root).isEmpty())
    }

    @Test
    fun `single repo compacts middle directories and sorts directories before files`() {
        val snapshots = listOf(
            snapshot("/repo", "README.md", reviewedLines = 1, unreviewedLines = 0),
            snapshot("/repo", "src/main/kotlin/a/b/Zeta.kt", reviewedLines = 0, unreviewedLines = 2),
            snapshot("/repo", "src/main/kotlin/a/b/alpha.kt", reviewedLines = 1, unreviewedLines = 1),
            snapshot("/repo", "src/main/kotlin/a/c/Beta.kt", reviewedLines = 2, unreviewedLines = 0),
            snapshot("/repo", "src/test/kotlin/a/b/ZetaTest.kt", reviewedLines = 0, unreviewedLines = 3),
            snapshot("/repo", "build.gradle.kts", reviewedLines = 0, unreviewedLines = 1)
        )

        val root = EzCrFileTreeBuilder.buildRoot(snapshots)
        assertEquals(3, root.childCount)

        // Directories first, then root-level files sorted case-insensitively
        val srcNode = root.childAt(0)
        val srcData = srcNode.userObject as EzCrTreeNodeData.DirectoryNode
        assertEquals("src", srcData.displayName)
        assertEquals("src", srcData.relativeDirPath)
        assertFalse(srcData.isRepoRoot)

        val buildFile = root.childAt(1).userObject as EzCrTreeNodeData.FileNode
        assertEquals("build.gradle.kts", buildFile.fileName)
        val readmeFile = root.childAt(2).userObject as EzCrTreeNodeData.FileNode
        assertEquals("README.md", readmeFile.fileName)

        // Inside `src`: `main/kotlin/a` and `test/kotlin/a/b`
        assertEquals(2, srcNode.childCount)
        val mainNode = srcNode.childAt(0)
        val mainData = mainNode.userObject as EzCrTreeNodeData.DirectoryNode
        assertEquals("main/kotlin/a", mainData.displayName)
        assertEquals("src/main/kotlin/a", mainData.relativeDirPath)

        val testNode = srcNode.childAt(1)
        val testData = testNode.userObject as EzCrTreeNodeData.DirectoryNode
        assertEquals("test/kotlin/a/b", testData.displayName)
        assertEquals("src/test/kotlin/a/b", testData.relativeDirPath)
        assertEquals(1, testNode.childCount)
        assertEquals("ZetaTest.kt", (testNode.childAt(0).userObject as EzCrTreeNodeData.FileNode).fileName)

        // Inside `src/main/kotlin/a`: `b` and `c`
        assertEquals(2, mainNode.childCount)
        val bNode = mainNode.childAt(0)
        assertEquals("b", (bNode.userObject as EzCrTreeNodeData.DirectoryNode).displayName)
        assertEquals(2, bNode.childCount)
        assertEquals("alpha.kt", (bNode.childAt(0).userObject as EzCrTreeNodeData.FileNode).fileName)
        assertEquals("Zeta.kt", (bNode.childAt(1).userObject as EzCrTreeNodeData.FileNode).fileName)

        val cNode = mainNode.childAt(1)
        assertEquals("c", (cNode.userObject as EzCrTreeNodeData.DirectoryNode).displayName)
        assertEquals(1, cNode.childCount)
        assertEquals("Beta.kt", (cNode.childAt(0).userObject as EzCrTreeNodeData.FileNode).fileName)
    }

    @Test
    fun `directory stops compacting when it contains direct files alongside subdirectories`() {
        val snapshots = listOf(
            snapshot("/repo", "src/a/RootInA.kt", reviewedLines = 1, unreviewedLines = 0),
            snapshot("/repo", "src/a/nested/Deep.kt", reviewedLines = 0, unreviewedLines = 2)
        )

        val root = EzCrFileTreeBuilder.buildRoot(snapshots)
        assertEquals(1, root.childCount)
        val srcANode = root.childAt(0)
        val srcAData = srcANode.userObject as EzCrTreeNodeData.DirectoryNode
        assertEquals("src/a", srcAData.displayName)
        assertEquals(2, srcANode.childCount)

        // Subdirectory `nested` comes before direct file `RootInA.kt`
        val nestedNode = srcANode.childAt(0)
        assertEquals("nested", (nestedNode.userObject as EzCrTreeNodeData.DirectoryNode).displayName)
        assertEquals("RootInA.kt", (srcANode.childAt(1).userObject as EzCrTreeNodeData.FileNode).fileName)
    }

    @Test
    fun `directory nodes aggregate review counts and diff statistics across descendants`() {
        val snapshots = listOf(
            snapshot("/repo", "pkg/Done.kt", reviewedLines = 3, unreviewedLines = 0, added = 3, deleted = 1),
            snapshot("/repo", "pkg/sub/Partial.kt", reviewedLines = 1, unreviewedLines = 2, added = 3, deleted = 2),
            snapshot(
                "/repo",
                "pkg/sub/Removed.kt",
                changeType = FileChangeType.DELETED,
                deletedFileReviewed = false,
                added = 0,
                deleted = 5
            )
        )

        val root = EzCrFileTreeBuilder.buildRoot(snapshots)
        val pkgNode = root.childAt(0)
        val pkgData = pkgNode.userObject as EzCrTreeNodeData.DirectoryNode

        assertEquals(3, pkgData.totalFiles)
        assertEquals(1, pkgData.reviewedFiles)
        assertEquals(7, pkgData.totalUnits) // 3 + 3 + 1(deleted file)
        assertEquals(4, pkgData.reviewedUnits) // 3 + 1 + 0
        assertEquals(3, pkgData.unreviewedUnits)
        assertEquals(6, pkgData.addedLinesCount)
        assertEquals(8, pkgData.deletedLinesCount)
        assertFalse(pkgData.isFullyReviewed)

        val fullyReviewedRoot = EzCrFileTreeBuilder.buildRoot(
            listOf(
                snapshot("/repo", "done/A.kt", reviewedLines = 2, unreviewedLines = 0),
                snapshot("/repo", "done/B.kt", changeType = FileChangeType.DELETED, deletedFileReviewed = true)
            )
        )
        val doneData = fullyReviewedRoot.childAt(0).userObject as EzCrTreeNodeData.DirectoryNode
        assertTrue(doneData.isFullyReviewed)
        assertEquals(2, doneData.totalFiles)
        assertEquals(2, doneData.reviewedFiles)
        assertEquals(3, doneData.reviewedUnits)
        assertEquals(3, doneData.totalUnits)
    }

    @Test
    fun `multi-repo snapshots group under disambiguated repository root nodes`() {
        val snapshots = listOf(
            snapshot("/workspace/team-a/service", "src/Main.kt", reviewedLines = 0, unreviewedLines = 2),
            snapshot("/workspace/team-b/service", "src/Main.kt", reviewedLines = 1, unreviewedLines = 0),
            snapshot("/workspace/shared-lib", "README.md", reviewedLines = 1, unreviewedLines = 0)
        )

        val root = EzCrFileTreeBuilder.buildRoot(snapshots)
        assertEquals(3, root.childCount)

        val repoNames = (0 until root.childCount).map {
            val data = root.childAt(it).userObject as EzCrTreeNodeData.DirectoryNode
            assertTrue(data.isRepoRoot)
            data.displayName
        }
        assertEquals(listOf("shared-lib", "team-a/service", "team-b/service"), repoNames)

        // Repository root is preserved separately from its child directory `src`
        val teamANode = root.childAt(1)
        assertEquals(1, teamANode.childCount)
        val teamASrc = teamANode.childAt(0).userObject as EzCrTreeNodeData.DirectoryNode
        assertEquals("src", teamASrc.displayName)
        assertFalse(teamASrc.isRepoRoot)
    }

    @Test
    fun `collectSnapshots and findPathsByKeys handle directory selections and deduplicate overlaps`() {
        val s1 = snapshot("/repo", "src/a/One.kt", reviewedLines = 0, unreviewedLines = 1)
        val s2 = snapshot("/repo", "src/a/Two.kt", reviewedLines = 1, unreviewedLines = 0)
        val s3 = snapshot("/repo", "README.md", reviewedLines = 0, unreviewedLines = 2)

        val root = EzCrFileTreeBuilder.buildRoot(listOf(s1, s2, s3))
        val dirNode = root.childAt(0)
        val fileOneNode = dirNode.childAt(0)
        val readmeNode = root.childAt(1)

        // Selecting both `src/a` directory and its child `One.kt` deduplicates cleanly
        val collected = EzCrFileTreeBuilder.collectSnapshots(listOf(dirNode, fileOneNode, readmeNode))
        assertEquals(listOf("src/a/One.kt", "src/a/Two.kt", "README.md"), collected.map { it.relativePath })

        val dirKey = (dirNode.userObject as EzCrTreeNodeData.DirectoryNode).key
        val paths = EzCrFileTreeBuilder.findPathsByKeys(
            root = root,
            fileKeys = setOf(EzCrFileTreeBuilder.snapshotKey(s3)),
            dirKeys = setOf(dirKey)
        )
        assertEquals(2, paths.size)
        assertEquals(
            setOf(dirNode, readmeNode),
            paths.map { it.lastPathComponent }.toSet()
        )
    }

    @Test
    fun `bilingual bundle contains all list and tree view localization keys`() {
        val keys = listOf(
            "tw.viewMode.list",
            "tw.viewMode.list.desc",
            "tw.viewMode.tree",
            "tw.viewMode.tree.desc",
            "tw.tree.expandAll",
            "tw.tree.collapseAll",
            "tw.tree.fileCount"
        )
        val prevLang = EzCrBundle.configuredLanguage
        try {
            EzCrBundle.configuredLanguage = UiLanguage.ZH_CN
            for (key in keys) {
                assertFalse("Missing ZH key: $key", EzCrBundle.msg(key, 3) == key)
            }
            assertEquals("3 个文件", EzCrBundle.msg("tw.tree.fileCount", 3))

            EzCrBundle.configuredLanguage = UiLanguage.EN
            for (key in keys) {
                assertFalse("Missing EN key: $key", EzCrBundle.msg(key, 3) == key)
            }
            assertEquals("1 file", EzCrBundle.msg("tw.tree.fileCount", 1))
            assertEquals("3 files", EzCrBundle.msg("tw.tree.fileCount", 3))
        } finally {
            EzCrBundle.configuredLanguage = prevLang
        }
    }

    private fun DefaultMutableTreeNode.childAt(index: Int): DefaultMutableTreeNode =
        getChildAt(index) as DefaultMutableTreeNode

    private fun snapshot(
        repoRootPath: String,
        relativePath: String,
        changeType: FileChangeType = FileChangeType.MODIFIED,
        reviewedLines: Int = 0,
        unreviewedLines: Int = 0,
        deletedFileReviewed: Boolean = false,
        added: Int = reviewedLines + unreviewedLines,
        deleted: Int = 0
    ): FileReviewSnapshot {
        val states = LinkedHashMap<Int, LineDiffState>()
        var line = 0
        repeat(reviewedLines) { states[line++] = LineDiffState.CHANGED_REVIEWED }
        repeat(unreviewedLines) { states[line++] = LineDiffState.CHANGED_UNREVIEWED }
        return FileReviewSnapshot(
            repoRootPath = repoRootPath,
            relativePath = relativePath,
            changeType = changeType,
            baseline = ReviewBaseline("origin/main"),
            baseRevision = "deadbeef",
            baseBlobHash = "blobhash",
            hunks = emptyList(),
            lineStates = states,
            deletedHunkReviewed = emptyMap(),
            deletedFileReviewed = deletedFileReviewed,
            addedLinesCount = added,
            deletedLinesCount = deleted
        )
    }
}
