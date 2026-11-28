package pub.izumi.ezcr.state

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.FileListViewMode
import pub.izumi.ezcr.model.UiLanguage

/**
 * Project-scoped EzCR settings stored strictly in `StoragePathMacros.WORKSPACE_FILE`
 * (`.idea/workspace.xml` / local IDE workspace storage), completely isolated from Git.
 */
@Service(Service.Level.PROJECT)
@State(
    name = "EzCrSettingsState",
    storages = [Storage(StoragePathMacros.WORKSPACE_FILE)]
)
class EzCrSettingsService(private val project: Project) :
    PersistentStateComponent<EzCrSettingsService.StateBean> {

    class StateBean {
        /**
         * Local or remote-tracking branch selected as the baseline.
         * Empty string (`""`) means no baseline is currently active.
         */
        var targetBranch: String = NO_BASELINE
        var targetDisplayLabel: String = ""
        var includeUntrackedFiles: Boolean = false
        var language: UiLanguage = UiLanguage.ZH_CN
        var highlightingEnabled: Boolean = true
        var showLineBackground: Boolean = true
        var showGutterMarkers: Boolean = true
        var showScrollbarStripes: Boolean = true
        var decorateProjectTree: Boolean = true
        var ignoreTrimWhitespace: Boolean = false
        var fileListViewMode: FileListViewMode = FileListViewMode.LIST

        // Optional RGB overrides (-1 means use theme-aware default color)
        var customUnreviewedBgLightRgb: Int = -1
        var customUnreviewedBgDarkRgb: Int = -1
        var customUnreviewedGutterRgb: Int = -1
        var customReviewedBgLightRgb: Int = -1
        var customReviewedBgDarkRgb: Int = -1
        var customReviewedGutterRgb: Int = -1
    }

    private var stateBean = StateBean()

    override fun getState(): StateBean = stateBean

    override fun loadState(state: StateBean) {
        stateBean = state
        EzCrBundle.configuredLanguage = stateBean.language
    }

    override fun noStateLoaded() {
        EzCrBundle.configuredLanguage = stateBean.language
    }

    val currentState: StateBean
        get() = stateBean

    val hasActiveBaseline: Boolean
        get() = stateBean.targetBranch.isNotBlank()

    fun setBaseline(ref: String, displayLabel: String = ref) {
        updateSettings { s ->
            s.targetBranch = ref.trim()
            s.targetDisplayLabel = displayLabel.trim().ifEmpty { ref.trim() }
        }
    }

    fun clearBaseline() {
        updateSettings { s ->
            s.targetBranch = NO_BASELINE
            s.targetDisplayLabel = ""
        }
    }

    /**
     * Persists tool-window file list presentation style without triggering a Git baseline re-diff.
     */
    fun setFileListViewMode(mode: FileListViewMode) {
        stateBean.fileListViewMode = mode
    }

    fun updateSettings(mutator: (StateBean) -> Unit) {
        mutator(stateBean)
        EzCrBundle.configuredLanguage = stateBean.language
        if (!project.isDisposed) {
            project.messageBus.syncPublisher(EzCrChangeListener.TOPIC).onSettingsChanged()
        }
    }

    companion object {
        const val NO_BASELINE = ""

        fun getInstance(project: Project): EzCrSettingsService = project.service()
    }
}
