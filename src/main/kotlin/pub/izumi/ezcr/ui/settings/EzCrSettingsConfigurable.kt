package pub.izumi.ezcr.ui.settings

import com.intellij.ide.DataManager
import com.intellij.openapi.options.Configurable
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
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.ComparisonMode
import pub.izumi.ezcr.model.UiLanguage
import pub.izumi.ezcr.state.EzCrSettingsService
import pub.izumi.ezcr.ui.EzCrColors
import java.awt.BorderLayout
import java.awt.Color
import java.awt.FlowLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Settings page under `Settings -> Tools -> EzCR Code Review`.
 */
class EzCrSettingsConfigurable(private val project: Project) : Configurable {

    private data class ModeOption(val mode: ComparisonMode, val label: String) {
        override fun toString(): String = label
    }

    private data class LangOption(val lang: UiLanguage, val label: String) {
        override fun toString(): String = label
    }

    private val targetBranchField = JBTextField(24)
    private val modeCombo = ComboBox<ModeOption>()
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

    override fun getDisplayName(): String = EzCrBundle.msg("settings.displayName")

    override fun createComponent(): JComponent {
        modeCombo.model = DefaultComboBoxModel(
            arrayOf(
                ModeOption(ComparisonMode.MERGE_BASE, EzCrBundle.msg("mode.mergeBase")),
                ModeOption(ComparisonMode.DIRECT_TIP, EzCrBundle.msg("mode.directTip"))
            )
        )
        languageCombo.model = DefaultComboBoxModel(
            arrayOf(
                LangOption(UiLanguage.ZH_CN, EzCrBundle.msg("lang.zh")),
                LangOption(UiLanguage.EN, EzCrBundle.msg("lang.en")),
                LangOption(UiLanguage.AUTO, EzCrBundle.msg("lang.auto"))
            )
        )

        includeUntrackedCheck.text = EzCrBundle.msg("settings.includeUntracked")
        ignoreWhitespaceCheck.text = EzCrBundle.msg("settings.ignoreWhitespace")
        enableHighlightCheck.text = EzCrBundle.msg("settings.enableHighlight")
        showLineBgCheck.text = EzCrBundle.msg("settings.showLineBg")
        showGutterCheck.text = EzCrBundle.msg("settings.showGutter")
        showStripeCheck.text = EzCrBundle.msg("settings.showStripe")
        decorateTreeCheck.text = EzCrBundle.msg("settings.decorateTree")

        val branchRow = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
            isOpaque = false
            add(targetBranchField)
            add(JButton(EzCrBundle.msg("git.clearBaseline.short")).apply {
                addActionListener { targetBranchField.text = "" }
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
                val keymapConf = allSettings?.find("preferences.keymap")
                if (allSettings != null && keymapConf != null) {
                    allSettings.select(keymapConf, "EzCR")
                } else {
                    ShowSettingsUtil.getInstance().showSettingsDialog(project, "preferences.keymap")
                }
            }
        }

        val hintLabel = JBLabel("<html><small>${EzCrBundle.msg("settings.targetBranch.hint")}</small></html>").apply {
            foreground = JBColor.GRAY
        }
        val isolationLabel = JBLabel("<html><small>${EzCrBundle.msg("settings.isolationNote")}</small></html>").apply {
            foreground = JBColor.GRAY
            border = JBUI.Borders.emptyTop(8)
        }

        val form = FormBuilder.createFormBuilder()
            .addComponent(TitledSeparator(EzCrBundle.msg("settings.section.git")))
            .addLabeledComponent(EzCrBundle.msg("settings.targetBranch"), branchRow)
            .addComponentToRightColumn(hintLabel)
            .addLabeledComponent(EzCrBundle.msg("settings.comparisonMode"), modeCombo)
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

        reset()
        return JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(6, 10)
            add(form, BorderLayout.NORTH)
        }
    }

    override fun isModified(): Boolean {
        val s = EzCrSettingsService.getInstance(project).currentState
        if (colorsResetRequested) return true
        if (targetBranchField.text.trim() != s.targetBranch) return true
        if ((modeCombo.selectedItem as? ModeOption)?.mode != s.comparisonMode) return true
        if ((languageCombo.selectedItem as? LangOption)?.lang != s.language) return true
        if (includeUntrackedCheck.isSelected != s.includeUntrackedFiles) return true
        if (ignoreWhitespaceCheck.isSelected != s.ignoreTrimWhitespace) return true
        if (enableHighlightCheck.isSelected != s.highlightingEnabled) return true
        if (showLineBgCheck.isSelected != s.showLineBackground) return true
        if (showGutterCheck.isSelected != s.showGutterMarkers) return true
        if (showStripeCheck.isSelected != s.showScrollbarStripes) return true
        if (decorateTreeCheck.isSelected != s.decorateProjectTree) return true

        val curUnrevBg = EzCrColors.unreviewedLineBackground(project).rgb and 0xFFFFFF
        val curUnrevGutter = EzCrColors.unreviewedGutterColor(project).rgb and 0xFFFFFF
        val curRevBg = EzCrColors.reviewedLineBackground(project).rgb and 0xFFFFFF
        val curRevGutter = EzCrColors.reviewedGutterColor(project).rgb and 0xFFFFFF

        if (rgbOf(unreviewedBgColorPanel.selectedColor) != curUnrevBg) return true
        if (rgbOf(unreviewedGutterColorPanel.selectedColor) != curUnrevGutter) return true
        if (rgbOf(reviewedBgColorPanel.selectedColor) != curRevBg) return true
        if (rgbOf(reviewedGutterColorPanel.selectedColor) != curRevGutter) return true

        return false
    }

    override fun apply() {
        val dark = !JBColor.isBright()
        EzCrSettingsService.getInstance(project).updateSettings { s ->
            val enteredBranch = targetBranchField.text.trim()
            if (enteredBranch != s.targetBranch) {
                s.targetBranch = enteredBranch
                s.targetDisplayLabel = enteredBranch
            }
            (modeCombo.selectedItem as? ModeOption)?.let { s.comparisonMode = it.mode }
            (languageCombo.selectedItem as? LangOption)?.let { s.language = it.lang }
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
    }

    override fun reset() {
        colorsResetRequested = false
        val s = EzCrSettingsService.getInstance(project).currentState
        targetBranchField.text = s.targetBranch
        for (i in 0 until modeCombo.itemCount) {
            if (modeCombo.getItemAt(i).mode == s.comparisonMode) {
                modeCombo.selectedIndex = i
                break
            }
        }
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

        unreviewedBgColorPanel.selectedColor = EzCrColors.unreviewedLineBackground(project)
        unreviewedGutterColorPanel.selectedColor = EzCrColors.unreviewedGutterColor(project)
        reviewedBgColorPanel.selectedColor = EzCrColors.reviewedLineBackground(project)
        reviewedGutterColorPanel.selectedColor = EzCrColors.reviewedGutterColor(project)
    }

    private fun rgbOf(c: Color?): Int? = c?.let { it.rgb and 0xFFFFFF }
}
