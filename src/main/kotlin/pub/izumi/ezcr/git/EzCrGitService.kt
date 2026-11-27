package pub.izumi.ezcr.git

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vfs.VirtualFile
import pub.izumi.ezcr.model.ComparisonMode
import pub.izumi.ezcr.model.FileChangeType
import git4idea.commands.Git
import git4idea.commands.GitCommand
import git4idea.commands.GitLineHandler
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import git4idea.util.GitFileUtils
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Collections

/**
 * Read-only Git baseline interrogation service.
 *
 * Strictly executes read-only Git queries (`rev-parse`, `merge-base`, `diff`, `ls-files`, `cat-file`)
 * off the EDT and caches immutable `<commitSha>:<path>` blobs in memory for zero-latency editor switching.
 * Never mutates Git staging area, branches, stashes, or working tree files.
 */
@Service(Service.Level.PROJECT)
class EzCrGitService(private val project: Project) {

    private val log = Logger.getInstance(EzCrGitService::class.java)

    data class ResolvedBaseline(
        val repository: GitRepository,
        val localBranchOrHead: String,
        val resolvedTargetBranch: String,
        val baseCommitHash: String
    )

    data class RawChangedFile(
        val relativePath: String,
        val oldRelativePath: String? = null,
        val changeType: FileChangeType
    )

    sealed class BaseBlobResult {
        data object Absent : BaseBlobResult()
        data object Binary : BaseBlobResult()
        data class Text(val content: String) : BaseBlobResult()
    }

    // Immutable blob cache keyed by "$repoRootPath|$commitSha|$relativePath"
    private val blobCache: MutableMap<String, BaseBlobResult> = Collections.synchronizedMap(
        object : LinkedHashMap<String, BaseBlobResult>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BaseBlobResult>?): Boolean {
                return size > 400
            }
        }
    )

    fun getRepositories(): List<GitRepository> {
        if (project.isDisposed) return emptyList()
        return GitRepositoryManager.getInstance(project).repositories
    }

    fun findRepositoryForFile(file: VirtualFile): GitRepository? {
        if (project.isDisposed || !file.isInLocalFileSystem) return null
        val manager = GitRepositoryManager.getInstance(project)
        val quick = manager.getRepositoryForFileQuick(file)
        if (quick != null) return quick
        if (com.intellij.openapi.application.ApplicationManager.getApplication().isDispatchThread) {
            return null
        }
        return manager.getRepositoryForFile(file)
    }

    fun listAvailableBranchNames(repo: GitRepository): List<String> {
        val names = LinkedHashSet<String>()
        // Remote branches first (sorted cleanly), then local branches
        repo.branches.remoteBranches
            .map { it.nameForLocalOperations }
            .sorted()
            .forEach { names.add(it) }

        repo.branches.localBranches
            .map { it.name }
            .sorted()
            .forEach { names.add(it) }

        return names.toList()
    }

    /**
     * Resolves the user-selected baseline ref (branch, tag, or commit hash) for [repo]
     * without assuming `master` or touching local Git state.
     * Returns `null` if [configuredTarget] is empty or does not exist in [repo].
     */
    fun resolveBaseline(
        repo: GitRepository,
        configuredTarget: String,
        displayLabel: String,
        mode: ComparisonMode
    ): ResolvedBaseline? {
        val trimmed = configuredTarget.trim()
        if (trimmed.isEmpty()) return null

        val localBranch = repo.currentBranchName ?: "DETACHED"

        // Try exact remote ref, local branch ref, tag ref, or raw commit/ref expression
        val refCandidates = listOf(
            "refs/remotes/$trimmed",
            "refs/heads/$trimmed",
            "refs/tags/$trimmed",
            trimmed
        )

        var targetTipSha: String? = null
        for (candidate in refCandidates) {
            val sha = revParseQuiet(repo.root, candidate)
            if (!sha.isNullOrBlank()) {
                targetTipSha = sha
                break
            }
        }

        val tipSha = targetTipSha ?: return null

        val baseSha = if (mode == ComparisonMode.MERGE_BASE) {
            computeMergeBase(repo.root, "HEAD", tipSha) ?: tipSha
        } else {
            tipSha
        }

        val effectiveLabel = displayLabel.trim().ifEmpty { trimmed }
        return ResolvedBaseline(
            repository = repo,
            localBranchOrHead = localBranch,
            resolvedTargetBranch = effectiveLabel,
            baseCommitHash = baseSha
        )
    }

    /**
     * Lists all files changed between [baseCommitHash] and the live working tree (including
     * committed branch changes, staged index changes, unstaged edits, and non-ignored untracked files).
     */
    fun listChangedFilesAgainstWorkingTree(
        repo: GitRepository,
        baseCommitHash: String
    ): List<RawChangedFile> {
        val results = LinkedHashMap<String, RawChangedFile>()

        // 1. Tracked changes between baseCommitHash and current working tree
        val diffHandler = GitLineHandler(project, repo.root, GitCommand.DIFF).apply {
            setSilent(true)
            addParameters("--name-status", "--find-renames", baseCommitHash, "--")
        }
        val diffRes = Git.getInstance().runCommand(diffHandler)
        if (diffRes.success()) {
            for (rawLine in diffRes.output) {
                val parsed = parseNameStatusLine(rawLine) ?: continue
                results[parsed.relativePath] = parsed
            }
        } else {
            log.warn("EzCR git diff --name-status failed: ${diffRes.errorOutputAsJoinedString}")
        }

        // 2. Untracked, non-ignored working tree files (newly created files not yet git-added)
        val untrackedHandler = GitLineHandler(project, repo.root, GitCommand.LS_FILES).apply {
            setSilent(true)
            addParameters("--others", "--exclude-standard")
        }
        val untrackedRes = Git.getInstance().runCommand(untrackedHandler)
        if (untrackedRes.success()) {
            for (rawLine in untrackedRes.output) {
                val path = unescapeGitPath(rawLine.trim())
                if (path.isNotEmpty() && !results.containsKey(path)) {
                    results[path] = RawChangedFile(
                        relativePath = path,
                        changeType = FileChangeType.ADDED
                    )
                }
            }
        }

        return results.values.sortedBy { it.relativePath }
    }

    /**
     * Reads the content of [relativePath] at immutable [baseCommitHash] (cached in memory).
     */
    fun getBaseFileContent(
        repoRoot: VirtualFile,
        baseCommitHash: String,
        relativePath: String,
        preferredCharset: Charset = StandardCharsets.UTF_8
    ): BaseBlobResult {
        val cacheKey = "${repoRoot.path}|$baseCommitHash|$relativePath"
        blobCache[cacheKey]?.let { return it }

        val computed = try {
            val bytes = GitFileUtils.getFileContent(project, repoRoot, baseCommitHash, relativePath)
            if (isProbablyBinary(bytes)) {
                BaseBlobResult.Binary
            } else {
                BaseBlobResult.Text(String(bytes, preferredCharset))
            }
        } catch (_: VcsException) {
            // File did not exist at baseCommitHash (newly added file)
            BaseBlobResult.Absent
        } catch (t: Throwable) {
            log.debug("EzCR base content lookup absent/error for $relativePath @ $baseCommitHash", t)
            BaseBlobResult.Absent
        }

        blobCache[cacheKey] = computed
        return computed
    }

    fun isFileIgnoredOrUntrackedCheck(repoRoot: VirtualFile, relativePath: String): Boolean {
        val checkIgnore = GitLineHandler(project, repoRoot, GitCommand.CHECK_IGNORE).apply {
            setSilent(true)
            addParameters("-q", "--", relativePath)
        }
        // git check-ignore exits 0 if ignored!
        return Git.getInstance().runCommand(checkIgnore).exitCode == 0
    }

    private fun revParseQuiet(repoRoot: VirtualFile, ref: String): String? {
        val handler = GitLineHandler(project, repoRoot, GitCommand.REV_PARSE).apply {
            setSilent(true)
            addParameters("--verify", "--quiet", "$ref^{commit}")
        }
        val res = Git.getInstance().runCommand(handler)
        if (!res.success()) return null
        return res.outputAsJoinedString.trim().takeIf { it.length >= 7 }
    }

    private fun computeMergeBase(repoRoot: VirtualFile, headRef: String, targetRef: String): String? {
        val handler = GitLineHandler(project, repoRoot, GitCommand.MERGE_BASE).apply {
            setSilent(true)
            addParameters(headRef, targetRef)
        }
        val res = Git.getInstance().runCommand(handler)
        if (!res.success()) return null
        return res.output.firstOrNull()?.trim()?.takeIf { it.length >= 7 }
    }

    companion object {
        fun getInstance(project: Project): EzCrGitService = project.service()

        fun isProbablyBinary(bytes: ByteArray): Boolean {
            val checkLen = minOf(bytes.size, 8000)
            for (i in 0 until checkLen) {
                if (bytes[i] == 0.toByte()) return true
            }
            return false
        }

        fun parseNameStatusLine(line: String): RawChangedFile? {
            if (line.isBlank()) return null
            val parts = line.split('\t')
            if (parts.size < 2) return null
            val statusToken = parts[0].trim()
            if (statusToken.isEmpty()) return null

            return when (statusToken[0]) {
                'A', 'C' -> {
                    val target = unescapeGitPath(parts.last())
                    RawChangedFile(relativePath = target, changeType = FileChangeType.ADDED)
                }
                'D' -> {
                    val target = unescapeGitPath(parts[1])
                    RawChangedFile(relativePath = target, changeType = FileChangeType.DELETED)
                }
                'R' -> {
                    if (parts.size >= 3) {
                        val oldPath = unescapeGitPath(parts[1])
                        val newPath = unescapeGitPath(parts[2])
                        RawChangedFile(
                            relativePath = newPath,
                            oldRelativePath = oldPath,
                            changeType = FileChangeType.RENAMED
                        )
                    } else {
                        null
                    }
                }
                'M', 'T', 'U' -> {
                    val target = unescapeGitPath(parts[1])
                    RawChangedFile(relativePath = target, changeType = FileChangeType.MODIFIED)
                }
                else -> null
            }
        }

        fun unescapeGitPath(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.length >= 2 && trimmed.startsWith('"') && trimmed.endsWith('"')) {
                return trimmed.substring(1, trimmed.length - 1)
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
            }
            return trimmed
        }
    }
}
