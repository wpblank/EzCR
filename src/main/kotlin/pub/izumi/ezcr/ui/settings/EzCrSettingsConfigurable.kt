package pub.izumi.ezcr.ui.settings

import com.intellij.ide.DataManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.options.ex.Settings
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.ColorPanel
import com.intellij.ui.JBColor
import com.intellij.ui.TitledSeparator
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import git4idea.repo.GitRepository
import pub.izumi.ezcr.git.EzCrGitService
import pub.izumi.ezcr.ui.ReviewProjectUi
import pub.izumi.ezcr.state.ReviewProject
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.BaselineKind
import pub.izumi.ezcr.model.ReviewBaseline
import pub.izumi.ezcr.model.UiLanguage
import pub.izumi.ezcr.state.EzCrPreferences
import pub.izumi.ezcr.state.EzCrSettingsService
import pub.izumi.ezcr.ui.EzCrColors
import java.awt.BorderLayout
import java.awt.Color
import java.awt.FlowLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

private const val KEYMAP_CONFIGURABLE_ID = "preferences.keymap"

/**
 * Settings page under `Settings -> Tools -> EzCR Code Review`.
 */
class EzCrSettingsConfigurable(private val project: Project) : Configurable {

    private data class LangOption(val lang: UiLanguage, val label: String) {
        override fun toString(): String = label
    }

    private var editingRepo: GitRepository? = null
    private var editingBranch: String? = null
    private var originalProject: ReviewProject? = null
    private val originalTarget: String get() = originalProject?.baseline?.ref.orEmpty()
    private val branchContext = JBLabel()
    private val baselineMode = ComboBox<String>()
    private val baselineField = JBTextField(24)
    private val includeUntrackedCheck = JBCheckBox()
    private val ignoreWhitespaceCheck = JBCheckBox()
    private val languageCombo = ComboBox<LangOption>()

    private val enableHighlightCheck = JBCheckBox()
    private val showLineBgCheck = JBCheckBox()
    private val showGutterCheck = JBCheckBox()
    private val showStripeCheck = JBCheckBox()
    private val decorateTreeCheck = JBCheckBox()

    private val unreviewedBgColorPanel = ColorPanel()
    private val unreviewedGutterColorPanel = ColorPanel()
    private val reviewedBgColorPanel = ColorPanel()
    private val reviewedGutterColorPanel = ColorPanel()

    private var colorsResetRequested = false
    private var panel: JPanel? = null

    override fun getDisplayName(): String = EzCrBundle.msg("settings.displayName")

    override fun createComponent(): JComponent = JPanel(BorderLayout()).also {
        it.border = JBUI.Borders.empty(6, 10)
        panel = it
        rebuildForm(it)
        reset()
    }

    private fun rebuildForm(panel: JPanel) {
        languageCombo.model = DefaultComboBoxModel(
            arrayOf(
                LangOption(UiLanguage.AUTO, EzCrBundle.msg("lang.auto")),
                LangOption(UiLanguage.ZH_CN, EzCrBundle.msg("lang.zh")),
                LangOption(UiLanguage.EN, EzCrBundle.msg("lang.en"))
            )
        )

        includeUntrackedCheck.text = EzCrBundle.msg("settings.includeUntracked")
        ignoreWhitespaceCheck.text = EzCrBundle.msg("settings.ignoreWhitespace")
        enableHighlightCheck.text = EzCrBundle.msg("settings.enableHighlight")
        showLineBgCheck.text = EzCrBundle.msg("settings.showLineBg")
        showGutterCheck.text = EzCrBundle.msg("settings.showGutter")
        showStripeCheck.text = EzCrBundle.msg("settings.showStripe")
        decorateTreeCheck.text = EzCrBundle.msg("settings.decorateTree")

        baselineMode.model = DefaultComboBoxModel(arrayOf(EzCrBundle.msg("baseline.branch"), EzCrBundle.msg("baseline.fixedCommit")))
        val branchRow = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
            isOpaque = false
            add(branchContext)
            add(baselineMode)
            add(baselineField)
            add(JButton(EzCrBundle.msg("projects.title")).apply {
                addActionListener {
                    val menu = ReviewProjectUi.projectMenu(project) {
                        if (baselineField.text.trim() == originalTarget) resetBranch()
                    }
                    JBPopupFactory.getInstance().createActionGroupPopup(
                        EzCrBundle.msg("projects.title"), menu,
                        DataContext.EMPTY_CONTEXT, JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, true
                    ).showUnderneathOf(this)
                }
            })
        }

        val resetColorsBtn = JButton(EzCrBundle.msg("settings.resetColors")).apply {
            addActionListener {
                colorsResetRequested = true
                val dark = !JBColor.isBright()
                unreviewedBgColorPanel.selectedColor =
                    if (dark) EzCrColors.DEFAULT_UNREVIEWED_BG_DARK else EzCrColors.DEFAULT_UNREVIEWED_BG_LIGHT
                unreviewedGutterColorPanel.selectedColor =
                    if (dark) EzCrColors.DEFAULT_UNREVIEWED_GUTTER_DARK else EzCrColors.DEFAULT_UNREVIEWED_GUTTER_LIGHT
                reviewedBgColorPanel.selectedColor =
                    if (dark) EzCrColors.DEFAULT_REVIEWED_BG_DARK else EzCrColors.DEFAULT_REVIEWED_BG_LIGHT
                reviewedGutterColorPanel.selectedColor =
                    if (dark) EzCrColors.DEFAULT_REVIEWED_GUTTER_DARK else EzCrColors.DEFAULT_REVIEWED_GUTTER_LIGHT
            }
        }

        val keymapBtn = JButton(EzCrBundle.msg("settings.keymapBtn")).apply {
            addActionListener {
                val dataContext = DataManager.getInstance().getDataContext(this)
                val allSettings = Settings.KEY.getData(dataContext)
                val keymapConf = allSettings?.find(KEYMAP_CONFIGURABLE_ID)
                if (allSettings != null && keymapConf != null) {
                    allSettings.select(keymapConf, "EzCR")
                } else {
                    ShowSettingsUtil.getInstance().showSettingsDialog(project, {
                        it is SearchableConfigurable && it.id == KEYMAP_CONFIGURABLE_ID
                    }, null)
                }
            }
        }

        val hintLabel = JBLabel("<html><small>${EzCrBundle.msg("settings.baseline.hint")}</small></html>").apply {
            foreground = JBColor.GRAY
        }
        val isolationLabel = JBLabel("<html><small>${EzCrBundle.msg("settings.isolationNote")}</small></html>").apply {
            foreground = JBColor.GRAY
            border = JBUI.Borders.emptyTop(8)
        }

        val form = FormBuilder.createFormBuilder()
            .addComponent(TitledSeparator(EzCrBundle.msg("settings.section.git")))
            .addLabeledComponent(EzCrBundle.msg("settings.baseline"), branchRow)
            .addComponentToRightColumn(hintLabel)
            .addVerticalGap(8)
            .addComponent(TitledSeparator(EzCrBundle.msg("settings.section.comparison")))
            .addComponent(includeUntrackedCheck)
            .addComponent(ignoreWhitespaceCheck)
            .addVerticalGap(8)
            .addComponent(TitledSeparator(EzCrBundle.msg("settings.section.ui")))
            .addLabeledComponent(EzCrBundle.msg("settings.language"), languageCombo)
            .addComponent(enableHighlightCheck)
            .addComponent(showLineBgCheck)
            .addComponent(showGutterCheck)
            .addComponent(showStripeCheck)
            .addComponent(decorateTreeCheck)
            .addComponent(keymapBtn)
            .addVerticalGap(8)
            .addComponent(TitledSeparator(EzCrBundle.msg("settings.section.colors")))
            .addLabeledComponent(EzCrBundle.msg("settings.color.unreviewedBg"), unreviewedBgColorPanel)
            .addLabeledComponent(EzCrBundle.msg("settings.color.unreviewedGutter"), unreviewedGutterColorPanel)
            .addLabeledComponent(EzCrBundle.msg("settings.color.reviewedBg"), reviewedBgColorPanel)
            .addLabeledComponent(EzCrBundle.msg("settings.color.reviewedGutter"), reviewedGutterColorPanel)
            .addComponent(resetColorsBtn)
            .addComponent(isolationLabel)
            .addComponentFillVertically(JPanel(), 0)
            .panel

        panel.removeAll()
        panel.add(form, BorderLayout.NORTH)
        panel.revalidate()
        panel.repaint()
    }

    override fun isModified(): Boolean {
        val s = EzCrPreferences.getInstance().currentState
        if (colorsResetRequested) return true
        if (baselineField.text.trim() != originalTarget) return true
        if ((languageCombo.selectedItem as? LangOption)?.lang != s.language) return true
        if (includeUntrackedCheck.isSelected != s.includeUntrackedFiles) return true
        if (ignoreWhitespaceCheck.isSelected != s.ignoreTrimWhitespace) return true
        if (enableHighlightCheck.isSelected != s.highlightingEnabled) return true
        if (showLineBgCheck.isSelected != s.showLineBackground) return true
        if (showGutterCheck.isSelected != s.showGutterMarkers) return true
        if (showStripeCheck.isSelected != s.showScrollbarStripes) return true
        if (decorateTreeCheck.isSelected != s.decorateProjectTree) return true

        val curUnrevBg = EzCrColors.unreviewedLineBackground().rgb and 0xFFFFFF
        val curUnrevGutter = EzCrColors.unreviewedGutterColor().rgb and 0xFFFFFF
        val curRevBg = EzCrColors.reviewedLineBackground().rgb and 0xFFFFFF
        val curRevGutter = EzCrColors.reviewedGutterColor().rgb and 0xFFFFFF

        if (rgbOf(unreviewedBgColorPanel.selectedColor) != curUnrevBg) return true
        if (rgbOf(unreviewedGutterColorPanel.selectedColor) != curUnrevGutter) return true
        if (rgbOf(reviewedBgColorPanel.selectedColor) != curRevBg) return true
        if (rgbOf(reviewedGutterColorPanel.selectedColor) != curRevGutter) return true

        return false
    }

    override fun apply() {
        val dark = !JBColor.isBright()
        val settings = EzCrSettingsService.getInstance(project)
        val target = baselineField.text.trim()
        if (target != originalTarget) {
            val repo = editingRepo
            if (repo == null || repo !in EzCrGitService.getInstance(project).getRepositories() ||
                repo.currentBranchName != editingBranch ||
                settings.projectFor(repo.root.path, editingBranch) != originalProject) {
                resetBranch()
                throw ConfigurationException(EzCrBundle.msg("projects.changed"))
            }
            val baseline = if (baselineMode.selectedIndex == 1) {
                ReviewProjectUi.resolveCommitInput(project, repo, target)
                    ?: throw ConfigurationException(EzCrBundle.msg("git.invalidCommit"))
            } else {
                val branches = EzCrGitService.getInstance(project).listAvailableBranches(repo)
                branches.firstOrNull { it.ref == target || it.label() == target } ?: ReviewBaseline(target)
            }
            if (!ReviewProjectUi.createProject(project, repo, editingBranch, baseline)) {
                throw ConfigurationException(EzCrBundle.msg("projects.notSaved"))
            }
            resetBranch()
        }
        val preferences = EzCrPreferences.getInstance()
        preferences.updateSettings { s ->
            s.includeUntrackedFiles = includeUntrackedCheck.isSelected
            s.ignoreTrimWhitespace = ignoreWhitespaceCheck.isSelected
            s.highlightingEnabled = enableHighlightCheck.isSelected
            s.showLineBackground = showLineBgCheck.isSelected
            s.showGutterMarkers = showGutterCheck.isSelected
            s.showScrollbarStripes = showStripeCheck.isSelected
            s.decorateProjectTree = decorateTreeCheck.isSelected

            if (colorsResetRequested) {
                s.customUnreviewedBgLightRgb = -1
                s.customUnreviewedBgDarkRgb = -1
                s.customUnreviewedGutterRgb = -1
                s.customReviewedBgLightRgb = -1
                s.customReviewedBgDarkRgb = -1
                s.customReviewedGutterRgb = -1
                colorsResetRequested = false
            } else {
                val defaultUnrevBg =
                    (if (dark) EzCrColors.DEFAULT_UNREVIEWED_BG_DARK else EzCrColors.DEFAULT_UNREVIEWED_BG_LIGHT).rgb and 0xFFFFFF
                val selUnrevBg = rgbOf(unreviewedBgColorPanel.selectedColor)
                if (selUnrevBg != null && selUnrevBg != defaultUnrevBg) {
                    if (dark) s.customUnreviewedBgDarkRgb = selUnrevBg else s.customUnreviewedBgLightRgb = selUnrevBg
                }

                val defaultUnrevGutter =
                    (if (dark) EzCrColors.DEFAULT_UNREVIEWED_GUTTER_DARK else EzCrColors.DEFAULT_UNREVIEWED_GUTTER_LIGHT).rgb and 0xFFFFFF
                val selUnrevGutter = rgbOf(unreviewedGutterColorPanel.selectedColor)
                if (selUnrevGutter != null && selUnrevGutter != defaultUnrevGutter) {
                    s.customUnreviewedGutterRgb = selUnrevGutter
                }

                val defaultRevBg =
                    (if (dark) EzCrColors.DEFAULT_REVIEWED_BG_DARK else EzCrColors.DEFAULT_REVIEWED_BG_LIGHT).rgb and 0xFFFFFF
                val selRevBg = rgbOf(reviewedBgColorPanel.selectedColor)
                if (selRevBg != null && selRevBg != defaultRevBg) {
                    if (dark) s.customReviewedBgDarkRgb = selRevBg else s.customReviewedBgLightRgb = selRevBg
                }

                val defaultRevGutter =
                    (if (dark) EzCrColors.DEFAULT_REVIEWED_GUTTER_DARK else EzCrColors.DEFAULT_REVIEWED_GUTTER_LIGHT).rgb and 0xFFFFFF
                val selRevGutter = rgbOf(reviewedGutterColorPanel.selectedColor)
                if (selRevGutter != null && selRevGutter != defaultRevGutter) {
                    s.customReviewedGutterRgb = selRevGutter
                }
            }
        }
        val language = (languageCombo.selectedItem as? LangOption)?.lang ?: return
        if (language != preferences.currentState.language) {
            preferences.setLanguage(language)
            panel?.let(::rebuildForm)
            reset()
        }
    }

    private fun resetBranch() {
        val git = EzCrGitService.getInstance(project)
        val repos = git.getRepositories()
        val repo = repos.singleOrNull() ?: FileEditorManager.getInstance(project).selectedFiles
            .firstNotNullOfOrNull { git.findRepositoryForFile(it) }
        editingRepo = repo
        editingBranch = repo?.currentBranchName
        originalProject = repo?.let { EzCrSettingsService.getInstance(project).projectFor(it.root.path, editingBranch) }
        baselineMode.selectedIndex = if (originalProject?.baseline?.kind == BaselineKind.COMMIT) 1 else 0
        baselineMode.isEnabled = originalProject == null && editingBranch != null
        baselineField.text = originalTarget
        baselineField.isEnabled = editingBranch != null
        baselineField.isEditable = originalProject == null && editingBranch != null
        branchContext.text = when {
            repo == null -> ""
            editingBranch == null -> EzCrBundle.msg("projects.detached")
            repos.size == 1 -> editingBranch
            else -> "${repo.root.presentableUrl} · $editingBranch"
        }
    }

    override fun reset() {
        colorsResetRequested = false
        val s = EzCrPreferences.getInstance().currentState
        resetBranch()
        for (i in 0 until languageCombo.itemCount) {
            if (languageCombo.getItemAt(i).lang == s.language) {
                languageCombo.selectedIndex = i
                break
            }
        }
        includeUntrackedCheck.isSelected = s.includeUntrackedFiles
        ignoreWhitespaceCheck.isSelected = s.ignoreTrimWhitespace
        enableHighlightCheck.isSelected = s.highlightingEnabled
        showLineBgCheck.isSelected = s.showLineBackground
        showGutterCheck.isSelected = s.showGutterMarkers
        showStripeCheck.isSelected = s.showScrollbarStripes
        decorateTreeCheck.isSelected = s.decorateProjectTree

        unreviewedBgColorPanel.selectedColor = EzCrColors.unreviewedLineBackground()
        unreviewedGutterColorPanel.selectedColor = EzCrColors.unreviewedGutterColor()
        reviewedBgColorPanel.selectedColor = EzCrColors.reviewedLineBackground()
        reviewedGutterColorPanel.selectedColor = EzCrColors.reviewedGutterColor()
    }

    override fun disposeUIResources() {
        panel = null
    }

    private fun rgbOf(c: Color?): Int? = c?.let { it.rgb and 0xFFFFFF }
}
