package pub.izumi.ezcr.state

import com.intellij.util.messages.Topic
import pub.izumi.ezcr.model.BaselineRefreshProgress

/**
 * Project-level MessageBus listener notified whenever EzCR settings, Git baseline,
 * or file/line review states are updated.
 */
interface EzCrChangeListener {
    fun onReviewSummaryUpdated() {}
    fun onFileSnapshotUpdated(repoRootPath: String, relativePath: String) {}
    fun onSettingsChanged() {}
    fun onProjectNamesChanged() {}

    companion object {
        @Topic.ProjectLevel
        val TOPIC: Topic<EzCrChangeListener> = Topic.create(
            "EzCR Review & Settings Change Topic",
            EzCrChangeListener::class.java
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
