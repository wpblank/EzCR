package pub.izumi.ezcr.state

import com.intellij.util.messages.Topic
import pub.izumi.ezcr.model.BaselineRefreshProgress
import pub.izumi.ezcr.model.FileListViewMode

/**
 * Application preference changes reach all open projects. Baseline and review updates
 * are published by the project that owns them.
 */
interface EzCrChangeListener {
    fun onReviewSummaryUpdated() {}
    fun onFileSnapshotUpdated(repoRootPath: String, relativePath: String) {}
    fun onSettingsChanged() {}
    fun onLanguageChanged() {}
    fun onFileListViewModeChanged(mode: FileListViewMode) {}
    fun onEditorHighlightingChanged() {}
    fun onProjectNamesChanged() {}

    companion object {
        @Topic.AppLevel
        @Topic.ProjectLevel
        val TOPIC: Topic<EzCrChangeListener> = Topic.create(
            "EzCR Review & Settings Change Topic",
            EzCrChangeListener::class.java, Topic.BroadcastDirection.TO_CHILDREN
        )
    }
}

fun interface EzCrRefreshListener {
    fun onRefreshProgressChanged(progress: BaselineRefreshProgress?)

    companion object {
        @Topic.ProjectLevel
        val TOPIC = Topic.create("EzCR Baseline Refresh", EzCrRefreshListener::class.java)
    }
}
