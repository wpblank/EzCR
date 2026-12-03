package pub.izumi.ezcr.coverage

import org.jacoco.core.analysis.Analyzer
import org.jacoco.core.analysis.CoverageBuilder
import org.jacoco.core.analysis.ICounter
import org.jacoco.core.data.ExecutionDataStore
import java.nio.file.Files
import java.nio.file.Path

enum class EzCrDisplayMode { REVIEW, COVERAGE }
internal enum class CoverageLine { EXECUTED, MISSED, UNKNOWN }

internal data class CoverageSource(
    val name: String,
    val packagePath: String,
    val topLevelNames: Set<String>,
    val outputRoot: Path,
    val stamp: Long,
    val fileTimestamp: Long,
    val diskTimestamp: Long
)

internal data class CoverageReport(
    val stamp: Long,
    val fileTimestamp: Long,
    val lines: Map<Int, CoverageLine>
) {
    fun state(line: Int) = lines[line] ?: CoverageLine.UNKNOWN
}

/** Analyze only exact launch output and source filenames, including nested/secondary Java classes. */
internal object ChangedLineCoverage {
    fun analyze(
        source: CoverageSource,
        classPaths: List<Path>,
        launchTime: Long,
        data: ExecutionDataStore
    ): CoverageReport? {
        if (source.diskTimestamp > launchTime || source.outputRoot !in classPaths) return null
        val dir = source.outputRoot.resolve(source.packagePath)
        if (!Files.isDirectory(dir)) return null
        val classes = Files.newDirectoryStream(dir, "*.class").use { paths ->
            paths.filter { path ->
                val simple = path.fileName.toString().removeSuffix(".class")
                source.topLevelNames.any { simple == it || simple.startsWith("$it\$") }
            }
        }
        if (classes.isEmpty()) return null
        if (source.topLevelNames.any { name -> classes.none { it.fileName.toString() == "$name.class" } }) return null
        val builder = CoverageBuilder()
        val analyzer = Analyzer(data, builder)
        for (file in classes) {
            val timestamp = Files.getLastModifiedTime(file).toMillis()
            if (timestamp < source.diskTimestamp || timestamp > launchTime) return null
            val relative = dir.relativize(file).let { Path.of(source.packagePath).resolve(it) }
            // Duplicate class definitions make the effective classloader source ambiguous.
            if (classPaths.any { it != source.outputRoot && Files.isRegularFile(it.resolve(relative)) }) return null
            Files.newInputStream(file).use { analyzer.analyzeClass(it, file.toString()) }
        }
        if (builder.noMatchClasses.isNotEmpty() ||
            builder.classes.any { it.sourceFileName != source.name || it.packageName != source.packagePath }
        ) return null
        val coverage = builder.sourceFiles.singleOrNull() ?: return null
        val lines = if (coverage.firstLine <= 0) emptyMap() else buildMap {
            for (i in coverage.firstLine..coverage.lastLine) {
                val counter = coverage.getLine(i).instructionCounter
                when {
                    counter.coveredCount > 0 -> put(i - 1, CoverageLine.EXECUTED)
                    counter.status == ICounter.NOT_COVERED -> put(i - 1, CoverageLine.MISSED)
                }
            }
        }
        return CoverageReport(source.stamp, source.fileTimestamp, lines)
    }
}
