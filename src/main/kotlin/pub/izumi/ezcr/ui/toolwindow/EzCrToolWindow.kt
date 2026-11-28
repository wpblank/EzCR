package pub.izumi.ezcr.ui.toolwindow

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.JBColor
import com.intellij.ui.PopupHandler
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.JBUI
import pub.izumi.ezcr.git.EzCrGitService
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.ComparisonMode
import pub.izumi.ezcr.model.FileChangeType
import pub.izumi.ezcr.model.FileReviewSnapshot
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.EzCrChangeListener
import pub.izumi.ezcr.state.EzCrRefreshListener
import pub.izumi.ezcr.state.EzCrSettingsService
import pub.izumi.ezcr.ui.EzCrColors
import pub.izumi.ezcr.ui.settings.EzCrSettingsConfigurable
import java.awt.BorderLayout
import java.awt.Component
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Point
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Box
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.ListSelectionModel

class EzCrToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        EzCrProjectService.getInstance(project).initializeIfNeeded()
        val panel = EzCrToolWindowPanel(project)
        val content = ContentFactory.getInstance().createContent(panel, "", false)
        Disposer.register(content, panel)
        toolWindow.contentManager.addContent(content)
    }
}

class EzCrToolWindowPanel(private val project: Project) : SimpleToolWindowPanel(true, true), Disposable {

    private val listModel = DefaultListModel<FileReviewSnapshot>()
    private val fileList = JBList(listModel).apply {
        selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        cellRenderer = FileSnapshotCellRenderer()
    }

    private var filterUnreviewedOnly = false

    private val branchButton = JButton().apply {
        isFocusable = false
        addActionListener { showBranchChooserPopup(this) }
    }

    private val modeButton = JButton().apply {
        isFocusable = false
        addActionListener { toggleComparisonMode() }
    }

    private val progressBar = JProgressBar(0, 100).apply {
        isStringPainted = true
    }

    private val summaryLabel = JBLabel()
    private val refreshLabel = JBLabel()
    private val refreshBar = JProgressBar().apply { isStringPainted = true }
    private val refreshRow = JPanel(BorderLayout(JBUI.scale(10), 0)).apply {
        isOpaque = false
        add(refreshLabel, BorderLayout.WEST)
        add(refreshBar, BorderLayout.CENTER)
    }

    init {
        val topContainer = JPanel(BorderLayout(0, JBUI.scale(4))).apply {
            border = JBUI.Borders.empty(4, 8, 6, 8)
        }

        val controlsRow = JPanel(BorderLayout(JBUI.scale(8), 0))
        val leftControls = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
            isOpaque = false
            add(JBLabel(EzCrBundle.msg("tw.targetLabel")))
            add(branchButton)
            add(modeButton)
        }
        controlsRow.add(leftControls, BorderLayout.WEST)

        val actionGroup = buildToolbarActions()
        val actionToolbar = ActionManager.getInstance()
            .createActionToolbar("EzCR.ToolWindowToolbar", actionGroup, true).apply {
                targetComponent = this@EzCrToolWindowPanel
            }
        controlsRow.add(actionToolbar.component, BorderLayout.EAST)
        topContainer.add(controlsRow, BorderLayout.NORTH)

        val progressRow = JPanel(BorderLayout(JBUI.scale(10), 0)).apply {
            isOpaque = false
            add(summaryLabel, BorderLayout.WEST)
            add(progressBar, BorderLayout.CENTER)
        }
        topContainer.add(Box.createVerticalBox().apply {
            add(progressRow)
            add(refreshRow)
        }, BorderLayout.SOUTH)

        val mainPanel = JPanel(BorderLayout()).apply {
            add(topContainer, BorderLayout.NORTH)
            add(JBScrollPane(fileList), BorderLayout.CENTER)
        }
        setContent(mainPanel)

        installListInteractions()

        val connection = project.messageBus.connect(this)
        connection.subscribe(EzCrChangeListener.TOPIC, object : EzCrChangeListener {
            override fun onReviewSummaryUpdated() {
                rebuildView()
            }

            override fun onSettingsChanged() {
                rebuildView()
            }
        })
        connection.subscribe(EzCrRefreshListener.TOPIC, EzCrRefreshListener { renderRefreshProgress() })

        rebuildView()
    }

    private fun buildToolbarActions(): DefaultActionGroup {
        val group = DefaultActionGroup()

        group.add(object : AnAction(
            { EzCrBundle.msg("tw.refresh") },
            AllIcons.Actions.Refresh
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = EzCrSettingsService.getInstance(project).hasActiveBaseline
            }

            override fun actionPerformed(e: AnActionEvent) {
                EzCrProjectService.getInstance(project).scheduleFullRefresh(10)
            }
        })

        group.add(object : AnAction(
            { EzCrBundle.msg("tw.fetchRemote") },
            AllIcons.Vcs.Fetch
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun actionPerformed(e: AnActionEvent) {
                EzCrProjectService.getInstance(project).fetchRemoteBranches()
            }
        })

        group.add(object : ToggleAction(
            { EzCrBundle.msg("tw.filterUnreviewed") },
            AllIcons.General.Filter
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun isSelected(e: AnActionEvent): Boolean = filterUnreviewedOnly
            override fun setSelected(e: AnActionEvent, state: Boolean) {
                filterUnreviewedOnly = state
                rebuildView()
            }
        })

        group.add(object : AnAction(
            { EzCrBundle.msg("tw.nextUnreviewed") },
            AllIcons.Actions.NextOccurence
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = EzCrSettingsService.getInstance(project).hasActiveBaseline
            }

            override fun actionPerformed(e: AnActionEvent) {
                EzCrProjectService.getInstance(project).navigateUnreviewed(null, forward = true)
            }
        })

        group.addSeparator()

        group.add(object : AnAction(
            { EzCrBundle.msg("tw.markSelectedFiles") },
            AllIcons.Actions.Checked
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = fileList.selectedValuesList.any { !it.isFullyReviewed }
            }

            override fun actionPerformed(e: AnActionEvent) {
                val selected = fileList.selectedValuesList
                if (selected.isNotEmpty()) {
                    EzCrProjectService.getInstance(project).setSnapshotsReviewed(selected, reviewed = true)
                }
            }
        })

        group.add(object : AnAction(
            { EzCrBundle.msg("tw.releaseSelectedFiles") },
            AllIcons.Actions.Undo
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = fileList.selectedValuesList.any { it.reviewedUnits > 0 }
            }

            override fun actionPerformed(e: AnActionEvent) {
                val selected = fileList.selectedValuesList
                if (selected.isNotEmpty()) {
                    EzCrProjectService.getInstance(project).setSnapshotsReviewed(selected, reviewed = false)
                }
            }
        })

        group.add(object : AnAction(
            { EzCrBundle.msg("tw.clearAll") },
            AllIcons.Actions.GC
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = EzCrProjectService.getInstance(project).getLatestSummary().reviewedUnits > 0
            }

            override fun actionPerformed(e: AnActionEvent) {
                val summary = EzCrProjectService.getInstance(project).getLatestSummary()
                val res = Messages.showYesNoDialog(
                    project,
                    EzCrBundle.msg("tw.clearAll.confirm.msg", summary.resolvedTargetBranch),
                    EzCrBundle.msg("tw.clearAll.confirm.title"),
                    Messages.getQuestionIcon()
                )
                if (res == Messages.YES) {
                    EzCrProjectService.getInstance(project).clearAllCurrentScopeReviews()
                }
            }
        })

        // Close active baseline button
        group.add(object : AnAction(
            { EzCrBundle.msg("git.clearBaseline.short") },
            AllIcons.Actions.Cancel
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = EzCrSettingsService.getInstance(project).hasActiveBaseline
            }

            override fun actionPerformed(e: AnActionEvent) {
                EzCrProjectService.getInstance(project).closeActiveBaseline()
            }
        })

        group.addSeparator()

        group.add(object : AnAction(
            { EzCrBundle.msg("tw.openSettings") },
            AllIcons.General.Settings
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun actionPerformed(e: AnActionEvent) {
                ShowSettingsUtil.getInstance().showSettingsDialog(project, EzCrSettingsConfigurable::class.java)
            }
        })

        return group
    }

    private fun installListInteractions() {
        fileList.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2 && e.button == MouseEvent.BUTTON1) {
                    val snap = fileList.selectedValue ?: return
                    EzCrProjectService.getInstance(project).openSnapshotAndJumpToUnreviewed(snap)
                }
            }
        })

        fileList.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER) {
                    val snap = fileList.selectedValue ?: return
                    EzCrProjectService.getInstance(project).openSnapshotAndJumpToUnreviewed(snap)
                }
            }
        })

        fileList.addMouseListener(object : PopupHandler() {
            override fun invokePopup(comp: Component, x: Int, y: Int) {
                val idx = fileList.locationToIndex(Point(x, y))
                if (idx >= 0 && !fileList.isSelectedIndex(idx)) {
                    fileList.selectedIndex = idx
                }
                val selected = fileList.selectedValuesList
                if (selected.isEmpty()) return

                val popupGroup = DefaultActionGroup().apply {
                    if (selected.size == 1) {
                        add(object : AnAction(EzCrBundle.msg("tw.jumpFirstUnreviewed")) {
                            override fun actionPerformed(e: AnActionEvent) {
                                EzCrProjectService.getInstance(project).openSnapshotAndJumpToUnreviewed(selected.first())
                            }
                        })
                        add(object : AnAction(EzCrBundle.msg("tw.openDiff")) {
                            override fun actionPerformed(e: AnActionEvent) {
                                EzCrProjectService.getInstance(project).openDiffWithBase(selected.first())
                            }
                        })
                        addSeparator()
                    }
                    add(object : AnAction(EzCrBundle.msg("tw.markSelectedFiles")) {
                        override fun actionPerformed(e: AnActionEvent) {
                            EzCrProjectService.getInstance(project).setSnapshotsReviewed(selected, reviewed = true)
                        }
                    })
                    add(object : AnAction(EzCrBundle.msg("tw.releaseSelectedFiles")) {
                        override fun actionPerformed(e: AnActionEvent) {
                            EzCrProjectService.getInstance(project).setSnapshotsReviewed(selected, reviewed = false)
                        }
                    })
                }

                val popupMenu = ActionManager.getInstance()
                    .createActionPopupMenu("EzCR.FileListPopup", popupGroup)
                popupMenu.component.show(comp, x, y)
            }
        })
    }

    private fun showBranchChooserPopup(anchor: JComponent) {
        val gitService = EzCrGitService.getInstance(project)
        val repo = gitService.getRepositories().firstOrNull() ?: return
        val branches = gitService.listAvailableBranchNames(repo)
        if (branches.isEmpty()) return

        val group = DefaultActionGroup()
        val settingsService = EzCrSettingsService.getInstance(project)
        val currentTarget = settingsService.currentState.targetBranch

        if (settingsService.hasActiveBaseline) {
            val activeLabel = settingsService.currentState.targetDisplayLabel.ifBlank { currentTarget }
            group.add(object : AnAction(EzCrBundle.msg("git.clearBaseline", activeLabel)) {
                override fun actionPerformed(e: AnActionEvent) {
                    EzCrProjectService.getInstance(project).closeActiveBaseline()
                }
            })
            group.addSeparator()
        }

        for (branchName in branches) {
            val label = if (branchName == currentTarget) "✓ $branchName" else branchName
            group.add(object : AnAction(label) {
                override fun actionPerformed(e: AnActionEvent) {
                    EzCrProjectService.getInstance(project).activateBaseline(branchName, branchName)
                }
            })
        }

        val popup = JBPopupFactory.getInstance().createActionGroupPopup(
            EzCrBundle.msg("tw.switchBranch"),
            group,
            DataContext.EMPTY_CONTEXT,
            JBPopupFactory.ActionSelectionAid.SPEEDSEARCH,
            true
        )
        popup.show(RelativePoint.getSouthWestOf(anchor))
    }

    private fun toggleComparisonMode() {
        EzCrSettingsService.getInstance(project).updateSettings { s ->
            s.comparisonMode = if (s.comparisonMode == ComparisonMode.MERGE_BASE) {
                ComparisonMode.DIRECT_TIP
            } else {
                ComparisonMode.MERGE_BASE
            }
        }
    }

    private fun rebuildView() {
        val service = EzCrProjectService.getInstance(project)
        val summary = service.getLatestSummary()
        val settings = EzCrSettingsService.getInstance(project).currentState
        renderRefreshProgress()

        modeButton.text = if (settings.comparisonMode == ComparisonMode.MERGE_BASE) {
            EzCrBundle.msg("mode.mergeBase.short")
        } else {
            EzCrBundle.msg("mode.directTip.short")
        }
        modeButton.toolTipText = if (settings.comparisonMode == ComparisonMode.MERGE_BASE) {
            EzCrBundle.msg("mode.mergeBase")
        } else {
            EzCrBundle.msg("mode.directTip")
        }

        if (settings.targetBranch.isNotBlank() && !service.isComparisonCurrent()) {
            branchButton.text = "${settings.targetDisplayLabel.ifBlank { settings.targetBranch }} ▾"
            branchButton.isEnabled = true
            summaryLabel.text = ""
            progressBar.isVisible = false
            fileList.emptyText.text = ""
            listModel.clear()
            return
        }

        if (!summary.hasGitRepo) {
            branchButton.text = EzCrBundle.msg("tw.selectBranchBtn")
            branchButton.isEnabled = false
            summaryLabel.text = EzCrBundle.msg("tw.summary.noRepo")
            summaryLabel.foreground = JBColor.GRAY
            progressBar.isVisible = false
            listModel.clear()
            return
        }

        branchButton.isEnabled = true

        if (!summary.hasActiveBaseline) {
            branchButton.text = EzCrBundle.msg("tw.selectBranchBtn")
            summaryLabel.text = EzCrBundle.msg("tw.summary.noBaseline")
            summaryLabel.foreground = JBColor.GRAY
            progressBar.isVisible = false
            fileList.emptyText.text = EzCrBundle.msg("tw.empty.noBaseline")
            listModel.clear()
            return
        }

        val shortShaSuffix = if (summary.baseCommitShort.isNotEmpty()) " (${summary.baseCommitShort})" else ""
        branchButton.text = "${summary.resolvedTargetBranch}$shortShaSuffix ▾"

        if (!summary.baselineValid) {
            summaryLabel.text = EzCrBundle.msg("tw.summary.invalidBaseline", summary.resolvedTargetBranch)
            summaryLabel.foreground = EzCrColors.BADGE_DELETED_FG
            progressBar.isVisible = false
            listModel.clear()
            return
        }

        if (summary.totalFiles == 0) {
            summaryLabel.text = EzCrBundle.msg("tw.summary.clean", summary.resolvedTargetBranch)
            summaryLabel.foreground = JBColor.foreground()
            progressBar.isVisible = false
            fileList.emptyText.text = EzCrBundle.msg("tw.empty.clean", summary.resolvedTargetBranch)
            listModel.clear()
            return
        }

        progressBar.isVisible = true
        progressBar.value = summary.progressPercent
        progressBar.string = "${summary.progressPercent}%"

        if (summary.unreviewedUnits == 0) {
            summaryLabel.text = EzCrBundle.msg(
                "tw.summary.allDone",
                summary.totalUnits,
                summary.totalFiles
            )
            summaryLabel.foreground = EzCrColors.BADGE_REVIEWED_FG
        } else {
            summaryLabel.text = EzCrBundle.msg(
                "tw.summary.progress",
                summary.reviewedUnits,
                summary.totalUnits,
                summary.progressPercent,
                summary.reviewedFiles,
                summary.totalFiles
            )
            summaryLabel.foreground = JBColor.foreground()
        }

        val previouslySelectedPaths = fileList.selectedValuesList
            .map { "${it.repoRootPath}::${it.relativePath}" }
            .toSet()

        val visibleFiles = if (filterUnreviewedOnly) {
            summary.files.filter { !it.isFullyReviewed }
        } else {
            summary.files
        }

        fileList.emptyText.text = if (filterUnreviewedOnly && summary.totalFiles > 0) {
            EzCrBundle.msg("tw.empty.allReviewedFiltered")
        } else {
            EzCrBundle.msg("tw.empty.clean", summary.resolvedTargetBranch)
        }

        listModel.clear()
        val indicesToSelect = ArrayList<Int>()
        listModel.addAll(visibleFiles)
        visibleFiles.forEachIndexed { idx, snap ->
            if (previouslySelectedPaths.contains("${snap.repoRootPath}::${snap.relativePath}")) {
                indicesToSelect.add(idx)
            }
        }
        if (indicesToSelect.isNotEmpty()) {
            fileList.selectedIndices = indicesToSelect.toIntArray()
        }
    }

    private fun renderRefreshProgress() {
        val progress = EzCrProjectService.getInstance(project).refreshProgress
        refreshRow.isVisible = progress != null
        if (progress == null) return

        val total = progress.totalFiles
        refreshLabel.text = EzCrBundle.msg(
            if (total == null) "tw.refresh.scanning" else "tw.refresh.comparing",
            progress.baselineLabel
        )
        refreshBar.isIndeterminate = total == null
        refreshBar.maximum = (total ?: 1).coerceAtLeast(1)
        refreshBar.value = if (total == 0) 1 else progress.processedFiles
        refreshBar.string = total?.let { EzCrBundle.msg("tw.refresh.files", progress.processedFiles, it) }.orEmpty()
    }

    override fun dispose() {}

    private class FileSnapshotCellRenderer : ColoredListCellRenderer<FileReviewSnapshot>() {
        override fun customizeCellRenderer(
            list: JList<out FileReviewSnapshot>,
            value: FileReviewSnapshot?,
            index: Int,
            selected: Boolean,
            hasFocus: Boolean
        ) {
            if (value == null) return
            ipad = JBUI.insets(3, 8)

            val (symbol, symbolColor) = when {
                value.isFullyReviewed -> "✓ " to EzCrColors.BADGE_REVIEWED_FG
                value.reviewedUnits > 0 -> "◐ " to EzCrColors.BADGE_UNREVIEWED_FG
                else -> "● " to EzCrColors.BADGE_UNREVIEWED_FG
            }
            append(
                symbol,
                SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD, if (selected) null else symbolColor)
            )

            val slashIdx = value.relativePath.lastIndexOf('/')
            val fileName = if (slashIdx >= 0) value.relativePath.substring(slashIdx + 1) else value.relativePath
            val parentDir = if (slashIdx > 0) value.relativePath.substring(0, slashIdx) else ""

            val nameStyle = when {
                value.changeType == FileChangeType.DELETED -> SimpleTextAttributes.STYLE_STRIKEOUT
                !value.isFullyReviewed -> Font.BOLD
                else -> SimpleTextAttributes.STYLE_PLAIN
            }
            append(fileName, SimpleTextAttributes(nameStyle, null))

            if (parentDir.isNotEmpty()) {
                append("  $parentDir", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
            }

            if (value.oldRelativePath != null) {
                append("  (← ${value.oldRelativePath})", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
            }

            append(
                "   +${value.addedLinesCount} / -${value.deletedLinesCount}  ",
                SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES
            )

            when {
                value.changeType == FileChangeType.DELETED && !value.isFullyReviewed -> {
                    append(
                        "[${EzCrBundle.msg("tw.file.deletedBadge")}]",
                        SimpleTextAttributes(
                            SimpleTextAttributes.STYLE_BOLD,
                            if (selected) null else EzCrColors.BADGE_DELETED_FG
                        )
                    )
                }
                value.isFullyReviewed -> {
                    append(
                        "[${EzCrBundle.msg("tw.file.reviewedBadge", value.reviewedUnits, value.totalReviewableUnits)}]",
                        SimpleTextAttributes(
                            SimpleTextAttributes.STYLE_PLAIN,
                            if (selected) null else EzCrColors.BADGE_REVIEWED_FG
                        )
                    )
                }
                else -> {
                    append(
                        "[${EzCrBundle.msg("tw.file.pendingBadge", value.reviewedUnits, value.totalReviewableUnits)}]",
                        SimpleTextAttributes(
                            SimpleTextAttributes.STYLE_BOLD,
                            if (selected) null else EzCrColors.BADGE_UNREVIEWED_FG
                        )
                    )
                }
            }
        }
    }
}
