package pub.izumi.ezcr.state

import com.intellij.util.messages.Topic

/**
 * Project-level MessageBus listener notified whenever EzCR settings, Git baseline,
 * or file/line review states are updated.
 */
interface EzCrChangeListener {
    fun onReviewSummaryUpdated() {}
    fun onFileSnapshotUpdated(repoRootPath: String, relativePath: String) {}
    fun onSettingsChanged() {}

    companion object {
        @Topic.ProjectLevel
        val TOPIC: Topic<EzCrChangeListener> = Topic.create(
            "EzCR Review & Settings Change Topic",
            EzCrChangeListener::class.java
        )
    }
}
