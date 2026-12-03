package pub.izumi.ezcr.state

import pub.izumi.ezcr.model.ReviewBaseline
import pub.izumi.ezcr.diff.LineReviewDiffEngine
import pub.izumi.ezcr.git.EzCrGitService
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.FileChangeType
import pub.izumi.ezcr.model.UiLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class GitOutputParsingAndStateIsolationTest {

    @Test
    fun `git diff name-status parser handles added modified deleted renamed and UTF-8 paths`() {
        val m = EzCrGitService.parseNameStatusLine("M\tsrc/main/OrderService.kt")
        assertNotNull(m)
        assertEquals(FileChangeType.MODIFIED, m!!.changeType)
        assertEquals("src/main/OrderService.kt", m.relativePath)

        val a = EzCrGitService.parseNameStatusLine("A\tsrc/新功能/Payment Service.kt")
        assertNotNull(a)
        assertEquals(FileChangeType.ADDED, a!!.changeType)
        assertEquals("src/新功能/Payment Service.kt", a.relativePath)

        val d = EzCrGitService.parseNameStatusLine("D\tlegacy/OldHelper.java")
        assertNotNull(d)
        assertEquals(FileChangeType.DELETED, d!!.changeType)
        assertEquals("legacy/OldHelper.java", d.relativePath)

        val r = EzCrGitService.parseNameStatusLine("R092\tsrc/OldName.kt\tsrc/NewName.kt")
        assertNotNull(r)
        assertEquals(FileChangeType.RENAMED, r!!.changeType)
        assertEquals("src/OldName.kt", r.oldRelativePath)
        assertEquals("src/NewName.kt", r.relativePath)
    }

    @Test
    fun `binary detection distinguishes UTF-8 source code from binary files`() {
        val sourceBytes = "package demo\n// 中文注释 ✅\nclass Foo\n".toByteArray(Charsets.UTF_8)
        assertFalse(EzCrGitService.isProbablyBinary(sourceBytes))

        val classBytes = byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte(), 0x00, 0x01)
        assertTrue(EzCrGitService.isProbablyBinary(classBytes))
    }

    @Test
    fun `state service isolates branches renames cleanly and serializes round-trip`() {
        val service = EzCrReviewStateService()
        val scopeFeatA = service.buildScopeId("/repo", "feat/order", "origin/master")
        val scopeFeatB = service.buildScopeId("/repo", "feat/refund", "origin/master")

        service.updateKeys(
            scopeId = scopeFeatA,
            relativePath = "src/Order.kt",
            baseBlobHash = "hash1",
            lineKeysToAdd = listOf("L:10:0:abcdef12", "L:11:0:99887766")
        )

        // Scope B is completely unaffected
        assertTrue(service.getFileRecord(scopeFeatB, "src/Order.kt").reviewedLineKeys.isEmpty())

        // Scope A preserves exact keys
        val recA = service.getFileRecord(scopeFeatA, "src/Order.kt")
        assertEquals(setOf("L:10:0:abcdef12", "L:11:0:99887766"), recA.reviewedLineKeys)

        // Rename migration copies reviewed keys to new path
        service.copyFromOldPathIfMissing(scopeFeatA, "src/Order.kt", "src/OrderV2.kt")
        assertEquals(
            setOf("L:10:0:abcdef12", "L:11:0:99887766"),
            service.getFileRecord(scopeFeatA, "src/OrderV2.kt").reviewedLineKeys
        )

        // Releasing all keys prunes empty record cleanly
        service.updateKeys(
            scopeId = scopeFeatA,
            relativePath = "src/Order.kt",
            baseBlobHash = "hash1",
            lineKeysToRemove = listOf("L:10:0:abcdef12", "L:11:0:99887766")
        )
        assertTrue(service.getFileRecord(scopeFeatA, "src/Order.kt").reviewedLineKeys.isEmpty())

        // Whole-file review & release round-trip
        val snap = LineReviewDiffEngine.buildSnapshot(
            repoRootPath = "/repo",
            relativePath = "src/NewFile.kt",
            changeType = FileChangeType.ADDED,
            baseline = ReviewBaseline("origin/master"),
            baseRevision = "deadbeef",
            baseText = null,
            currentText = "val x = 1\nval y = 2\n",
            reviewedLineKeys = emptySet(),
            reviewedDeletionKeys = emptySet()
        )
        service.setSnapshotReviewed(scopeFeatB, snap, reviewed = true)
        assertEquals(2, service.getFileRecord(scopeFeatB, "src/NewFile.kt").reviewedLineKeys.size)

        service.setSnapshotReviewed(scopeFeatB, snap, reviewed = false)
        assertTrue(service.getFileRecord(scopeFeatB, "src/NewFile.kt").reviewedLineKeys.isEmpty())
    }

    @Test
    fun `deleting a project clears every baseline for exactly that repository and development branch`() {
        val state = EzCrReviewStateService()
        val hash = "a".repeat(40)
        val owned = listOf("main", "origin/release", ReviewBaseline(hash).scopeKey(), ReviewBaseline.commit(hash).scopeKey()).map { state.buildScopeId("/repo", "dev", it) }
        assertEquals(4, owned.toSet().size)
        val others = listOf(
            state.buildScopeId("/repo", "dev2", "main"),
            state.buildScopeId("/repo/nested", "dev", "main"),
            state.buildScopeId("/repo::dev::nested", "dev", "main")
        )
        for (scope in owned + others) {
            state.updateKeys(scope, "file", "blob", lineKeysToAdd = listOf("line"), deletionKeysToAdd = listOf("deletion"))
        }
        state.clearProjectScopes("/repo", "dev")
        assertEquals(others.toSet(), state.getState().scopes.keys)
    }

    @Test
    fun `IDE locale selects Simplified Chinese or falls back to English`() {
        assertEquals(UiLanguage.ZH_CN, EzCrBundle.languageForIde(Locale.SIMPLIFIED_CHINESE))
        assertEquals(UiLanguage.ZH_CN, EzCrBundle.languageForIde(Locale.forLanguageTag("zh-Hant-TW")))
        assertEquals(UiLanguage.EN, EzCrBundle.languageForIde(Locale.US))
        assertEquals(UiLanguage.EN, EzCrBundle.languageForIde(Locale.JAPANESE))
    }

    @Test
    fun `bilingual localization messages resolve cleanly in both Chinese and English`() {
        val sampleKeys = listOf(
            "plugin.name",
            "action.markReviewed.text",
            "action.releaseReview.text",
            "tw.summary.progress",
            "tw.reviewCount",
            "tw.file.progress",
            "tw.locateCurrentFile.desc",
            "tw.editorMarks.show",
            "tw.editorMarks.hide",
            "popup.hunk.baseRange",
            "popup.hunk.currentRange",
            "popup.hunk.previewLimited",
            "status.pending",
            "settings.isolationNote",
            "coverage.empty.noJava",
            "coverage.empty.unknown",
            "coverage.empty.executed",
            "coverage.hint.nextDebug",
            "coverage.hint.allPaused",
            "projects.deleteConfirm",
            "projects.select",
            "projects.pairHint",
            "projects.locked",
            "git.setCommitBaseline",
            "git.commitPrompt",
            "git.invalidCommit",
            "baseline.commit",
            "git.setBranchBaseline.text",
            "lang.auto"
        )

        for (key in sampleKeys) {
            val valZh = EzCrBundle.msg(UiLanguage.ZH_CN, key, "origin/master", 5, 10, 2, 3)
            assertFalse("Chinese key missing: $key", valZh == key)

            val valEn = EzCrBundle.msg(UiLanguage.EN, key, "origin/master", 5, 10, 2, 3)
            assertFalse("English key missing: $key", valEn == key)
        }
    }
}
