package pub.izumi.ezcr.ui.toolwindow

import pub.izumi.ezcr.model.FileReviewSnapshot
import java.io.File
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreePath

sealed interface EzCrTreeNodeData {
    data object RootNode : EzCrTreeNodeData

    data class DirectoryNode(
        val key: String,
        val repoRootPath: String,
        val relativeDirPath: String,
        val displayName: String,
        val isRepoRoot: Boolean,
        val totalFiles: Int,
        val reviewedFiles: Int,
        val totalUnits: Int,
        val reviewedUnits: Int,
        val addedLinesCount: Int,
        val deletedLinesCount: Int
    ) : EzCrTreeNodeData {
        val unreviewedUnits: Int
            get() = (totalUnits - reviewedUnits).coerceAtLeast(0)

        val isFullyReviewed: Boolean
            get() = totalFiles > 0 && reviewedFiles == totalFiles
    }

    data class FileNode(
        val snapshot: FileReviewSnapshot,
        val fileName: String
    ) : EzCrTreeNodeData {
        val key: String
            get() = EzCrFileTreeBuilder.snapshotKey(snapshot)
    }
}

/**
 * Pure tree model builder for EzCR's Tree View mode.
 *
 * Groups changed files by directory hierarchy (and repository root when a project has multiple
 * Git repositories), compacts single-child middle directory chains, aggregates review progress
 * statistics on every directory node, and keeps directories ordered before files.
 */
object EzCrFileTreeBuilder {

    private class MutableDirEntry(
        val repoRootPath: String,
        var relativeDirPath: String,
        var displayName: String,
        val isRepoRoot: Boolean
    ) {
        val subDirs = LinkedHashMap<String, MutableDirEntry>()
        val files = ArrayList<FileReviewSnapshot>()
    }

    private data class BuiltSubtree(
        val node: DefaultMutableTreeNode,
        val totalFiles: Int,
        val reviewedFiles: Int,
        val totalUnits: Int,
        val reviewedUnits: Int,
        val addedLinesCount: Int,
        val deletedLinesCount: Int
    )

    private val NAME_COMPARATOR = compareBy<String>({ it.lowercase() }, { it })

    fun snapshotKey(snapshot: FileReviewSnapshot): String =
        "${snapshot.repoRootPath}::${snapshot.relativePath}"

    fun directoryKey(repoRootPath: String, relativeDirPath: String, isRepoRoot: Boolean): String =
        if (isRepoRoot) "REPO::$repoRootPath" else "DIR::$repoRootPath::$relativeDirPath"

    fun buildRoot(
        snapshots: List<FileReviewSnapshot>,
        compactMiddleDirectories: Boolean = true
    ): DefaultMutableTreeNode {
        val root = DefaultMutableTreeNode(EzCrTreeNodeData.RootNode)
        if (snapshots.isEmpty()) return root

        val groupedByRepo = snapshots.groupBy { it.repoRootPath }
        val multiRepo = groupedByRepo.size > 1

        if (multiRepo) {
            val repoLabels = buildRepoDisplayNames(groupedByRepo.keys)
            val sortedRepos = groupedByRepo.entries.sortedWith(
                compareBy<Map.Entry<String, List<FileReviewSnapshot>>>({ (repoLabels[it.key] ?: it.key).lowercase() })
                    .thenBy { repoLabels[it.key] ?: it.key }
                    .thenBy { it.key }
            )
            for ((repoRootPath, repoSnapshots) in sortedRepos) {
                val repoEntry = MutableDirEntry(
                    repoRootPath = repoRootPath,
                    relativeDirPath = "",
                    displayName = repoLabels[repoRootPath] ?: repoRootPath,
                    isRepoRoot = true
                )
                insertSnapshotsIntoDir(repoEntry, repoSnapshots)
                root.add(materializeDir(repoEntry, compactMiddleDirectories).node)
            }
        } else {
            val (repoRootPath, repoSnapshots) = groupedByRepo.entries.first()
            val virtualRoot = MutableDirEntry(
                repoRootPath = repoRootPath,
                relativeDirPath = "",
                displayName = "",
                isRepoRoot = true
            )
            insertSnapshotsIntoDir(virtualRoot, repoSnapshots)

            val builtChildren = buildSortedChildren(virtualRoot, compactMiddleDirectories)
            for (child in builtChildren) {
                root.add(child.node)
            }
        }

        return root
    }

    fun collectSnapshots(nodes: Collection<DefaultMutableTreeNode>): List<FileReviewSnapshot> {
        val collected = LinkedHashMap<String, FileReviewSnapshot>()

        fun visit(node: DefaultMutableTreeNode) {
            when (val data = node.userObject) {
                is EzCrTreeNodeData.FileNode -> {
                    collected.putIfAbsent(data.key, data.snapshot)
                }
                is EzCrTreeNodeData.DirectoryNode, is EzCrTreeNodeData.RootNode -> {
                    for (i in 0 until node.childCount) {
                        val child = node.getChildAt(i) as? DefaultMutableTreeNode ?: continue
                        visit(child)
                    }
                }
            }
        }

        for (node in nodes) {
            visit(node)
        }
        return collected.values.toList()
    }

    fun collectAllDirectoryKeys(root: DefaultMutableTreeNode): Set<String> {
        val keys = LinkedHashSet<String>()

        fun visit(node: DefaultMutableTreeNode) {
            val data = node.userObject
            if (data is EzCrTreeNodeData.DirectoryNode) {
                keys.add(data.key)
            }
            for (i in 0 until node.childCount) {
                val child = node.getChildAt(i) as? DefaultMutableTreeNode ?: continue
                visit(child)
            }
        }

        visit(root)
        return keys
    }

    fun findPathsByKeys(
        root: DefaultMutableTreeNode,
        fileKeys: Set<String>,
        dirKeys: Set<String> = emptySet()
    ): List<TreePath> {
        if (fileKeys.isEmpty() && dirKeys.isEmpty()) return emptyList()
        val result = ArrayList<TreePath>()

        fun visit(node: DefaultMutableTreeNode) {
            when (val data = node.userObject) {
                is EzCrTreeNodeData.FileNode -> {
                    if (data.key in fileKeys) {
                        result.add(TreePath(node.path))
                    }
                }
                is EzCrTreeNodeData.DirectoryNode -> {
                    if (data.key in dirKeys) {
                        result.add(TreePath(node.path))
                    }
                }
                else -> {}
            }
            for (i in 0 until node.childCount) {
                val child = node.getChildAt(i) as? DefaultMutableTreeNode ?: continue
                visit(child)
            }
        }

        visit(root)
        return result
    }

    private fun insertSnapshotsIntoDir(
        rootDir: MutableDirEntry,
        snapshots: List<FileReviewSnapshot>
    ) {
        for (snapshot in snapshots) {
            val segments = normalizeRelativePath(snapshot.relativePath)
                .split('/')
                .filter { it.isNotEmpty() }

            if (segments.size <= 1) {
                rootDir.files.add(snapshot)
                continue
            }

            var current = rootDir
            val pathBuilder = StringBuilder()
            for (i in 0 until segments.size - 1) {
                val seg = segments[i]
                if (pathBuilder.isNotEmpty()) pathBuilder.append('/')
                pathBuilder.append(seg)
                val relDir = pathBuilder.toString()
                current = current.subDirs.getOrPut(seg) {
                    MutableDirEntry(
                        repoRootPath = rootDir.repoRootPath,
                        relativeDirPath = relDir,
                        displayName = seg,
                        isRepoRoot = false
                    )
                }
            }
            current.files.add(snapshot)
        }
    }

    private fun materializeDir(
        rawEntry: MutableDirEntry,
        compactMiddleDirectories: Boolean
    ): BuiltSubtree {
        var entry = rawEntry
        if (compactMiddleDirectories && !entry.isRepoRoot) {
            while (entry.files.isEmpty() && entry.subDirs.size == 1) {
                val onlyChild = entry.subDirs.values.first()
                entry = MutableDirEntry(
                    repoRootPath = entry.repoRootPath,
                    relativeDirPath = onlyChild.relativeDirPath,
                    displayName = "${entry.displayName}/${onlyChild.displayName}",
                    isRepoRoot = false
                ).apply {
                    subDirs.putAll(onlyChild.subDirs)
                    files.addAll(onlyChild.files)
                }
            }
        }

        val childSubtrees = buildSortedChildren(entry, compactMiddleDirectories)

        var totalFiles = 0
        var reviewedFiles = 0
        var totalUnits = 0
        var reviewedUnits = 0
        var addedLines = 0
        var deletedLines = 0

        for (child in childSubtrees) {
            totalFiles += child.totalFiles
            reviewedFiles += child.reviewedFiles
            totalUnits += child.totalUnits
            reviewedUnits += child.reviewedUnits
            addedLines += child.addedLinesCount
            deletedLines += child.deletedLinesCount
        }

        val dirData = EzCrTreeNodeData.DirectoryNode(
            key = directoryKey(entry.repoRootPath, entry.relativeDirPath, entry.isRepoRoot),
            repoRootPath = entry.repoRootPath,
            relativeDirPath = entry.relativeDirPath,
            displayName = entry.displayName,
            isRepoRoot = entry.isRepoRoot,
            totalFiles = totalFiles,
            reviewedFiles = reviewedFiles,
            totalUnits = totalUnits,
            reviewedUnits = reviewedUnits,
            addedLinesCount = addedLines,
            deletedLinesCount = deletedLines
        )

        val dirNode = DefaultMutableTreeNode(dirData)
        for (child in childSubtrees) {
            dirNode.add(child.node)
        }

        return BuiltSubtree(
            node = dirNode,
            totalFiles = totalFiles,
            reviewedFiles = reviewedFiles,
            totalUnits = totalUnits,
            reviewedUnits = reviewedUnits,
            addedLinesCount = addedLines,
            deletedLinesCount = deletedLines
        )
    }

    private fun buildSortedChildren(
        entry: MutableDirEntry,
        compactMiddleDirectories: Boolean
    ): List<BuiltSubtree> {
        val dirSubtrees = entry.subDirs.values
            .map { materializeDir(it, compactMiddleDirectories) }
            .sortedWith(
                compareBy<BuiltSubtree, String>(NAME_COMPARATOR) {
                    (it.node.userObject as EzCrTreeNodeData.DirectoryNode).displayName
                }.thenBy {
                    (it.node.userObject as EzCrTreeNodeData.DirectoryNode).relativeDirPath
                }
            )

        val fileSubtrees = entry.files
            .map { snapshot ->
                val fileName = extractFileName(snapshot.relativePath)
                BuiltSubtree(
                    node = DefaultMutableTreeNode(EzCrTreeNodeData.FileNode(snapshot, fileName)),
                    totalFiles = 1,
                    reviewedFiles = if (snapshot.isFullyReviewed) 1 else 0,
                    totalUnits = snapshot.totalReviewableUnits,
                    reviewedUnits = snapshot.reviewedUnits,
                    addedLinesCount = snapshot.addedLinesCount,
                    deletedLinesCount = snapshot.deletedLinesCount
                )
            }
            .sortedWith(
                compareBy<BuiltSubtree, String>(NAME_COMPARATOR) {
                    (it.node.userObject as EzCrTreeNodeData.FileNode).fileName
                }.thenBy {
                    (it.node.userObject as EzCrTreeNodeData.FileNode).snapshot.relativePath
                }
            )

        return dirSubtrees + fileSubtrees
    }

    private fun buildRepoDisplayNames(repoRoots: Set<String>): Map<String, String> {
        val baseNames = repoRoots.associateWith { root ->
            val trimmed = root.trimEnd('/', '\\')
            File(trimmed).name.ifBlank { root }
        }
        val nameCounts = baseNames.values.groupingBy { it }.eachCount()
        val candidateNames = repoRoots.associateWith { root ->
            val base = baseNames[root] ?: root
            if ((nameCounts[base] ?: 0) > 1) {
                val parentName = File(root.trimEnd('/', '\\')).parentFile?.name
                if (!parentName.isNullOrBlank()) "$parentName/$base" else root
            } else {
                base
            }
        }
        val candidateCounts = candidateNames.values.groupingBy { it }.eachCount()
        return repoRoots.associateWith { root ->
            val candidate = candidateNames[root] ?: root
            if ((candidateCounts[candidate] ?: 0) > 1) root else candidate
        }
    }

    private fun normalizeRelativePath(path: String): String =
        path.replace('\\', '/').trim('/')

    private fun extractFileName(relativePath: String): String {
        val normalized = normalizeRelativePath(relativePath)
        val idx = normalized.lastIndexOf('/')
        return if (idx >= 0) normalized.substring(idx + 1) else normalized
    }
}
