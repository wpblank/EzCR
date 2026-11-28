package pub.izumi.ezcr.git

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.ArrayUtil
import com.intellij.vcsUtil.VcsFileUtil
import git4idea.GitUtil
import git4idea.commands.Git
import git4idea.commands.GitBinaryHandler
import git4idea.commands.GitCommand
import git4idea.commands.GitHandlerInputProcessorUtil
import git4idea.commands.GitLineHandler
import git4idea.repo.GitRepository
import git4idea.repo.GitRepositoryManager
import git4idea.util.GitFileUtils
import pub.izumi.ezcr.model.ComparisonMode
import pub.izumi.ezcr.model.FileChangeType
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Read-only Git baseline interrogation service.
 *
 * Strictly executes read-only Git queries (`rev-parse`, `merge-base`, `diff`, `ls-files`, `check-ignore`, `cat-file`)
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

    private data class BlobKey(val root: VirtualFile, val revision: String, val path: String)

    private class Blob(val bytes: ByteArray) {
        val binary = isProbablyBinary(bytes)
    }

    private data class BlobRequest(val key: BlobKey, val hash: String)

    private val blobCache = LinkedHashMap<BlobKey, Blob?>(256, 0.75f, true)
    private var cachedBlobBytes = 0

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
     * committed branch changes, staged index changes, and unstaged edits to tracked files).
     * Non-ignored untracked files are included only when explicitly requested.
     */
    fun listChangedFilesAgainstWorkingTree(
        repo: GitRepository,
        baseCommitHash: String,
        includeUntrackedFiles: Boolean = false
    ): List<RawChangedFile> {
        val results = LinkedHashMap<String, RawChangedFile>()

        // 1. Tracked changes between baseCommitHash and current working tree
        val diffHandler = GitLineHandler(
            project, repo.root, GitCommand.DIFF, PATH_OUTPUT_CONFIG + "diff.autoRefreshIndex=false"
        ).apply {
            setSilent(true)
            setCharset(Charsets.UTF_8)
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

        if (includeUntrackedFiles) {
            val untrackedHandler = GitLineHandler(project, repo.root, GitCommand.LS_FILES, PATH_OUTPUT_CONFIG).apply {
                setSilent(true)
                setCharset(Charsets.UTF_8)
                addParameters("--others", "--exclude-standard")
            }
            val untrackedRes = Git.getInstance().runCommand(untrackedHandler)
            if (untrackedRes.success()) {
                for (rawLine in untrackedRes.output) {
                    val path = unescapeGitPath(rawLine)
                    if (path.isNotEmpty()) {
                        results.putIfAbsent(path, RawChangedFile(relativePath = path, changeType = FileChangeType.ADDED))
                    }
                }
            }
        }

        return results.values.sortedBy { it.relativePath }
    }

    /** Checks only the requested editor paths against Git's index. */
    fun findTrackedPaths(repoRoot: VirtualFile, relativePaths: Collection<String>): Set<String> {
        if (relativePaths.isEmpty()) return emptySet()
        val requestedPaths = relativePaths.toSet()
        val pathspecs = requestedPaths.map { ":(literal)$it" }
        return buildSet {
            for (chunk in VcsFileUtil.chunkArguments(pathspecs)) {
                val handler = GitLineHandler(project, repoRoot, GitCommand.LS_FILES, PATH_OUTPUT_CONFIG).apply {
                    setSilent(true)
                    setCharset(Charsets.UTF_8)
                    addParameters("--cached", "--")
                    addParameters(chunk)
                }
                val result = Git.getInstance().runCommand(handler)
                if (result.success()) {
                    result.output.asSequence().map(::unescapeGitPath).filterTo(this) { it in requestedPaths }
                } else {
                    log.warn("EzCR git ls-files --cached failed: ${result.errorOutputAsJoinedString}")
                }
            }
        }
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
        val key = BlobKey(repoRoot, baseCommitHash, relativePath)
        val (cached, cachedBlob) = synchronized(blobCache) { blobCache.containsKey(key) to blobCache[key] }
        val blob = if (cached) cachedBlob else try {
            Blob(GitFileUtils.getFileContent(project, repoRoot, baseCommitHash, relativePath)).also {
                rememberBlob(key, it)
            }
        } catch (_: VcsException) {
            null
        }
        return when {
            blob == null -> BaseBlobResult.Absent
            blob.binary -> BaseBlobResult.Binary
            else -> BaseBlobResult.Text(String(blob.bytes, preferredCharset))
        }
    }

    fun preloadBaseFiles(repoRoot: VirtualFile, revision: String, paths: Set<String>) {
        val keys = paths.asSequence()
            .filter { '\n' !in it && '\r' !in it && !it.first().isWhitespace() }
            .map { BlobKey(repoRoot, revision, it) }
            .filterNot { synchronized(blobCache) { blobCache.containsKey(it) } }
            .toList()
        if (keys.size < 2) return

        val metadata = GitLineHandler(project, repoRoot, GitCommand.CAT_FILE).apply {
            setSilent(true)
            setCharset(Charsets.UTF_8)
            addParameters("--batch-check", "-z")
            setInputProcessor(GitHandlerInputProcessorUtil.writeLines(
                keys.map { "$revision:${it.path}" }, "\u0000", Charsets.UTF_8, false
            ))
        }
        val result = Git.getInstance().runCommand(metadata)
        if (!result.success() || result.output.size != keys.size) return

        val batch = ArrayList<BlobRequest>()
        var batchBytes = 0
        for ((key, line) in keys.zip(result.output)) {
            if (line == "$revision:${key.path} missing") {
                rememberBlob(key, null)
                continue
            }
            val fields = line.split(' ')
            if (fields.size != 3 || fields[1] != "blob") continue
            val size = fields[2].toIntOrNull()?.takeIf { it in 0..MAX_BATCH_BYTES } ?: continue
            if (batchBytes + size > MAX_BATCH_BYTES) {
                loadBlobBatch(repoRoot, batch)
                batch.clear()
                batchBytes = 0
            }
            batch.add(BlobRequest(key, fields[0]))
            batchBytes += size
        }
        if (batch.isNotEmpty()) loadBlobBatch(repoRoot, batch)
    }

    private fun loadBlobBatch(repoRoot: VirtualFile, batch: List<BlobRequest>) {
        // Smudge/textconv filters can change the byte count in the response.
        val marker = "\u0001${UUID.randomUUID()}"
        val separator = marker.toByteArray(Charsets.UTF_8)
        val requests = batch.map { "${it.hash} ${it.key.path}" }
        val handler = GitBinaryHandler(project, repoRoot, GitCommand.CAT_FILE).apply {
            setSilent(true)
            GitFileUtils.addTextConvParameters(project, this, false)
            addParameters("--batch=$marker%(objectname) %(rest)", "-z")
            setInputProcessor(GitHandlerInputProcessorUtil.writeLines(requests, "\u0000", Charsets.UTF_8, false))
        }
        val output = try {
            handler.run()
        } catch (e: VcsException) {
            log.debug("EzCR could not batch-read baseline files", e)
            return
        }
        var offset = 0
        for ((request, name) in batch.zip(requests)) {
            val header = "$marker$name\n".toByteArray(Charsets.UTF_8)
            if (!ArrayUtil.startsWith(output, offset, header)) return
            val from = offset + header.size
            val nextHeader = ArrayUtil.indexOf(output, separator, from)
            offset = if (nextHeader < 0) output.size else nextHeader
            if (offset <= from || output[offset - 1] != '\n'.code.toByte()) return
            rememberBlob(request.key, Blob(output.copyOfRange(from, offset - 1)))
        }
    }

    private fun rememberBlob(key: BlobKey, blob: Blob?) {
        val size = blob?.bytes?.size ?: 0
        if (size > MAX_BATCH_BYTES) return
        synchronized(blobCache) {
            cachedBlobBytes -= blobCache.put(key, blob)?.bytes?.size ?: 0
            cachedBlobBytes += size
            val oldest = blobCache.entries.iterator()
            while (blobCache.size > 400 || cachedBlobBytes > 64 * 1024 * 1024) {
                cachedBlobBytes -= oldest.next().value?.bytes?.size ?: 0
                oldest.remove()
            }
        }
    }

    /** Matches working-tree ignore rules even for paths tracked in the index or baseline. */
    fun findIgnoredPaths(repoRoot: VirtualFile, relativePaths: Set<String>): Set<String> {
        if (relativePaths.isEmpty()) return emptySet()

        // A leading ./ keeps filenames starting with ':' from being interpreted as pathspecs.
        val paths = relativePaths.map { "./$it" }
        val handler = GitBinaryHandler(project, repoRoot, GitCommand.CHECK_IGNORE).apply {
            setSilent(true)
            addParameters("--no-index", "--stdin", "-z")
            setInputProcessor(GitHandlerInputProcessorUtil.writeLines(paths, "\u0000", Charsets.UTF_8, false))
        }
        return try {
            handler.run().toString(Charsets.UTF_8).splitToSequence('\u0000')
                .filter { it.isNotEmpty() }
                .map { it.removePrefix("./") }
                .toSet()
        } catch (e: VcsException) {
            log.warn("EzCR git check-ignore failed", e)
            // Git can reject a deleted path whose former parent is now a symlink. Check the other paths.
            relativePaths.filterTo(mutableSetOf()) { path ->
                val singlePathHandler = GitLineHandler(project, repoRoot, GitCommand.CHECK_IGNORE).apply {
                    setSilent(true)
                    addParameters("--no-index", "--quiet", "--", "./$path")
                }
                Git.getInstance().runCommand(singlePathHandler).success()
            }
        }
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
        private const val MAX_BATCH_BYTES = 16 * 1024 * 1024
        private val PATH_OUTPUT_CONFIG = listOf("core.quotepath=false")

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

        fun unescapeGitPath(raw: String): String = GitUtil.unescapePath(raw)
    }
}
