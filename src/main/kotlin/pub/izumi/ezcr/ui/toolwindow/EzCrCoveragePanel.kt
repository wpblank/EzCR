package pub.izumi.ezcr.ui.toolwindow

import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.ListSpeedSearch
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import pub.izumi.ezcr.coverage.CoverageHistory
import pub.izumi.ezcr.coverage.CoverageLauncher
import pub.izumi.ezcr.coverage.CoverageLine
import pub.izumi.ezcr.coverage.CoveragePhase
import pub.izumi.ezcr.coverage.EzCrCoverageService
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.FileReviewSnapshot
import pub.izumi.ezcr.model.ProjectReviewSummary
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.ReviewProject
import java.awt.BorderLayout
import java.awt.Component
import java.awt.GridLayout
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.BoxLayout
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel

internal class EzCrCoveragePanel(
    private val project: Project,
    private val showProjects: (javax.swing.JComponent) -> Unit
) : JPanel(BorderLayout()) {
    private data class Row(
        val path: String, val relative: String, val line: Int,
        val executed: Int, val missed: Int, val unknown: Int
    )

    private class RowRenderer : JPanel(GridLayout(2, 1)), ListCellRenderer<Row> {
        private val defaults = DefaultListCellRenderer()
        private val file = JLabel().apply { putClientProperty("html.disable", true) }
        private val counts = JLabel()
        private val padding = JBUI.Borders.empty(3, 8)

        init {
            add(file)
            add(counts)
        }

        override fun getListCellRendererComponent(
            list: JList<out Row>, value: Row, index: Int, isSelected: Boolean, cellHasFocus: Boolean
        ): Component {
            val native = defaults.getListCellRendererComponent(list, "", index, isSelected, cellHasFocus)
            background = native.background
            border = JBUI.Borders.compound(defaults.border, padding)
            val directory = value.relative.substringBeforeLast('/', "")
            file.text = listOf(value.relative.substringAfterLast('/'), directory).filter(String::isNotEmpty).joinToString("  ·  ")
            file.font = list.font
            file.foreground = native.foreground
            counts.text = EzCrBundle.msg("coverage.file.stats", value.executed, value.missed, value.unknown)
            counts.font = JBUI.Fonts.smallFont()
            counts.foreground = native.foreground
            toolTipText = value.path
            getAccessibleContext().accessibleName = "${value.path}, ${counts.text}"
            return this
        }
    }

    private val coverage = EzCrCoverageService.getInstance(project)
    private val comparison = EzCrProjectService.getInstance(project)
    private var selectedProject: ReviewProject? = null
    private val launcher get() = CoverageLauncher.getInstance(project)
    private val message = JBLabel().apply { border = JBUI.Borders.empty(4, 5, 5, 5) }
    private val statistics = JBLabel().apply { border = JBUI.Borders.empty(0, 5, 5, 5) }
    private val model = DefaultListModel<Row>()
    private val list = object : JBList<Row>(model) {
        override fun getScrollableTracksViewportWidth() = true
    }.apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        cellRenderer = RowRenderer()
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2 && e.button == MouseEvent.BUTTON1 &&
                    locationToIndex(e.point).takeIf { it >= 0 }?.let { getCellBounds(it, it).contains(e.point) } == true
                ) openSelected()
            }
        })
        val enter = "ezcr.openCoverageFile"
        inputMap.put(javax.swing.KeyStroke.getKeyStroke("ENTER"), enter)
        actionMap.put(enter, object : javax.swing.AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent?) = openSelected()
        })
    }
    private val scopeButton = JButton().apply { addActionListener { showProjects(this) } }
    private val refresh = JButton().apply { addActionListener { coverage.refreshNow() } }
    private val clear = JButton().apply {
        addActionListener {
            val review = selectedProject ?: return@addActionListener
            val result = Messages.showYesNoDialog(project, EzCrBundle.msg("coverage.clear.confirm", review.displayName()),
                EzCrBundle.msg("coverage.clear"), Messages.getWarningIcon())
            if (result == Messages.YES) coverage.clear(review)
        }
    }
    private val resume = JButton().apply {
        addActionListener { selectedProject?.let(coverage::resume) }
    }
    private val debug = JButton().apply {
        addActionListener {
            val java = launcher ?: return@addActionListener
            if (java.canLaunch()) java.launch() else comparison.notifyInfo(EzCrBundle.msg("coverage.hint.java"))
        }
    }
    private var rows = emptyList<Row>()
    private val onlyMissed = JBCheckBox().apply { addActionListener { updateList() } }

    init {
        ListSpeedSearch.installOn(list) { it.relative }
        val tools = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEADING, 4, 1)).apply {
                add(scopeButton)
                add(debug)
            })
            add(JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEADING, 4, 1)).apply {
                add(refresh)
                add(clear)
                add(resume)
            })
            add(JPanel(java.awt.FlowLayout(java.awt.FlowLayout.LEADING, 4, 1)).apply { add(onlyMissed) })
            add(JPanel(BorderLayout()).apply {
                add(message, BorderLayout.NORTH)
                add(statistics, BorderLayout.SOUTH)
            })
        }
        add(tools, BorderLayout.NORTH)
        add(JBScrollPane(list), BorderLayout.CENTER)
    }

    fun rebuild(entry: ReviewProject?, summary: ProjectReviewSummary) {
        selectedProject = entry
        val paused = entry?.let(coverage::paused) == true
        debug.text = EzCrBundle.msg("coverage.debug")
        refresh.text = EzCrBundle.msg("coverage.refresh")
        clear.text = EzCrBundle.msg("coverage.clear")
        resume.text = EzCrBundle.msg("coverage.resume")
        onlyMissed.text = EzCrBundle.msg("coverage.onlyMissed")
        val activeProjects = comparison.activeCoverageProjects().filter { entry == null || it == entry }
        val scopeLabel = entry?.displayName() ?: EzCrBundle.msg(if (activeProjects.isEmpty()) "projects.select" else "projects.all")
        scopeButton.text = "$scopeLabel ▾"
        val hasBaseline = comparison.isComparisonCurrent() && summary.hasActiveBaseline && summary.baselineValid && activeProjects.isNotEmpty()
        val canCollect = activeProjects.any { !coverage.paused(it) }
        debug.isEnabled = hasBaseline && launcher != null && coverage.canLaunch() && canCollect
        refresh.isEnabled = activeProjects.any { coverage.isRecording(CoverageHistory.scopeOf(it)) }
        clear.isEnabled = entry != null && !paused
        clear.isVisible = !paused
        resume.isVisible = paused
        val problem = coverage.problemKey
        message.text = when {
            launcher == null -> EzCrBundle.msg("coverage.hint.unavailable")
            paused -> EzCrBundle.msg("coverage.paused")
            entry != null && activeProjects.isEmpty() ->
                summary.inactiveHint.ifEmpty { EzCrBundle.msg("projects.checkoutHint", entry.localBranch) }
            !comparison.isComparisonCurrent() -> EzCrBundle.msg("coverage.error.baselineBusy")
            !summary.baselineValid -> EzCrBundle.msg("projects.unresolved", summary.unresolvedProjects.joinToString())
            !hasBaseline -> EzCrBundle.msg("coverage.hint.baseline")
            !canCollect -> EzCrBundle.msg("coverage.hint.allPaused")
            coverage.phase == CoveragePhase.RECORDING && !refresh.isEnabled -> EzCrBundle.msg("coverage.hint.nextDebug")
            problem != null -> EzCrBundle.msg(problem)
            else -> EzCrBundle.msg("coverage.phase.${coverage.phase.name.lowercase()}")
        }

        message.toolTipText = message.text
        rows = if (hasBaseline) summary.files.mapNotNull(::coverageRow) else emptyList()
        statistics.isVisible = rows.isNotEmpty()
        statistics.text = EzCrBundle.msg("coverage.file.stats", rows.sumOf { it.executed },
            rows.sumOf { it.missed }, rows.sumOf { it.unknown })
        onlyMissed.isEnabled = hasBaseline
        updateList()
    }

    private fun coverageRow(snapshot: FileReviewSnapshot): Row? {
        if (snapshot.lineStates.isEmpty() || !snapshot.relativePath.endsWith(".java")) return null
        val path = EzCrCoverageService.pathOf(snapshot)
        val file = LocalFileSystem.getInstance().findFileByPath(path) ?: return null
        val report = coverage.reportFor(file, snapshot.reviewScopeId)
        val changed = snapshot.lineStates.keys
        var executed = 0
        var missed = 0
        var firstMissed = Int.MAX_VALUE
        for (line in changed) {
            when (report?.state(line)) {
                CoverageLine.EXECUTED -> executed++
                CoverageLine.MISSED -> {
                    missed++
                    firstMissed = minOf(firstMissed, line)
                }
                else -> Unit
            }
        }
        val target = if (missed > 0) firstMissed else changed.min()
        return Row(path, snapshot.relativePath, target, executed, missed, changed.size - executed - missed)
    }

    private fun updateList() {
        val visible = if (onlyMissed.isSelected) rows.filter { it.missed > 0 } else rows
        list.emptyText.text = when {
            !onlyMissed.isEnabled -> ""
            rows.isEmpty() -> EzCrBundle.msg("coverage.empty.noJava")
            rows.any { it.unknown > 0 } -> EzCrBundle.msg("coverage.empty.unknown")
            else -> EzCrBundle.msg("coverage.empty.executed")
        }
        if (model.size() == visible.size && visible.indices.all { model[it].path == visible[it].path }) {
            visible.forEachIndexed { index, row ->
                if (row != model[index]) model.setElementAt(row, index)
            }
        } else {
            val previous = list.selectedValue?.path
            model.clear()
            model.addAll(visible)
            list.selectedIndex = visible.indexOfFirst { it.path == previous }
        }
        list.repaint()
    }

    private fun openSelected() {
        val row = list.selectedValue ?: return
        val file = LocalFileSystem.getInstance().findFileByPath(row.path) ?: return
        OpenFileDescriptor(project, file, row.line, 0).navigate(true)
    }
}
