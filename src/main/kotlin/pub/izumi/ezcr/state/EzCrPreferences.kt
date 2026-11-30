package pub.izumi.ezcr.state

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
import pub.izumi.ezcr.model.FileListViewMode
import pub.izumi.ezcr.model.UiLanguage

internal const val EZCR_STORAGE_FILE = "ezcr.xml"

@Service(Service.Level.APP)
@State(name = "EzCrPreferences", storages = [Storage(EZCR_STORAGE_FILE, roamingType = RoamingType.DISABLED)])
class EzCrPreferences : PersistentStateComponent<EzCrPreferences.StateBean> {
    data class StateBean(
        var includeUntrackedFiles: Boolean = false,
        var language: UiLanguage = UiLanguage.AUTO,
        var highlightingEnabled: Boolean = true,
        var showLineBackground: Boolean = true,
        var showGutterMarkers: Boolean = true,
        var showScrollbarStripes: Boolean = true,
        var decorateProjectTree: Boolean = true,
        var ignoreTrimWhitespace: Boolean = false,
        var fileListViewMode: FileListViewMode = FileListViewMode.LIST,
        var customUnreviewedBgLightRgb: Int = -1,
        var customUnreviewedBgDarkRgb: Int = -1,
        var customUnreviewedGutterRgb: Int = -1,
        var customReviewedBgLightRgb: Int = -1,
        var customReviewedBgDarkRgb: Int = -1,
        var customReviewedGutterRgb: Int = -1
    )

    @Volatile
    var currentState = StateBean()
        private set

    override fun getState(): StateBean = currentState

    override fun loadState(state: StateBean) {
        currentState = state
    }

    fun updateSettings(mutator: (StateBean) -> Unit) {
        val updated = currentState.copy().apply(mutator)
        if (updated == currentState) return
        currentState = updated
        ApplicationManager.getApplication().messageBus.syncPublisher(EzCrChangeListener.TOPIC).onSettingsChanged()
    }

    fun setLanguage(language: UiLanguage) {
        if (currentState.language == language) return
        currentState = currentState.copy(language = language)
        ApplicationManager.getApplication().messageBus.syncPublisher(EzCrChangeListener.TOPIC).onLanguageChanged()
    }

    fun setFileListViewMode(mode: FileListViewMode) {
        if (currentState.fileListViewMode == mode) return
        currentState = currentState.copy(fileListViewMode = mode)
        ApplicationManager.getApplication().messageBus.syncPublisher(EzCrChangeListener.TOPIC).onFileListViewModeChanged(mode)
    }

    fun setHighlightingEnabled(enabled: Boolean) {
        if (currentState.highlightingEnabled == enabled) return
        currentState = currentState.copy(highlightingEnabled = enabled)
        ApplicationManager.getApplication().messageBus.syncPublisher(EzCrChangeListener.TOPIC).onEditorHighlightingChanged()
    }

    companion object {
        fun getInstance(): EzCrPreferences = service()
    }
}
