package pub.izumi.ezcr.ui.toolwindow

import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import pub.izumi.ezcr.state.ReviewProject
import pub.izumi.ezcr.coverage.CoverageHistory
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import pub.izumi.ezcr.coverage.CoverageLauncher
import pub.izumi.ezcr.coverage.CoverageLine
import pub.izumi.ezcr.coverage.EzCrCoverageService
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.service.EzCrProjectService
import java.awt.BorderLayout
import java.awt.Component
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.BoxLayout
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListSelectionModel

internal class EzCrCoveragePanel(
    private val project: Project,
    private val selectedProject: () -> ReviewProject?,
    private val showProjects: (javax.swing.JComponent) -> Unit
) : JPanel(BorderLayout()) {
    private data class Row(
        val path: String, val relative: String, val line: Int,
        val executed: Int, val missed: Int, val unknown: Int
    )

    private val coverage = EzCrCoverageService.getInstance(project)
    private val summary = EzCrProjectService.getInstance(project)
    private val launcher get() = CoverageLauncher.getInstance(project)
    private val message = JBLabel().apply { border = JBUI.Borders.empty(4, 5, 5, 5) }
    private val statistics = JBLabel().apply { border = JBUI.Borders.empty(0, 5, 5, 5) }
    private val model = DefaultListModel<Row>()
    private val list = JBList<Row>(model).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean
            ): Component {
                val cell = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
                if (value is Row) {
                    text = "${value.relative}    ${EzCrBundle.msg("coverage.file.stats", value.executed, value.missed, value.unknown)}"
                    toolTipText = value.path
                }
                return cell
            }
        }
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
            val review = selectedProject() ?: return@addActionListener
            val result = Messages.showYesNoDialog(project, EzCrBundle.msg("coverage.clear.confirm", review.displayName()),
                EzCrBundle.msg("coverage.clear"), Messages.getWarningIcon())
            if (result == Messages.YES) coverage.clear(review)
        }
    }
    private val resume = JButton().apply {
        addActionListener { selectedProject()?.let(coverage::resume) }
    }
    private val debug = JButton().apply {
        addActionListener {
            val java = launcher ?: return@addActionListener
            if (java.canLaunch()) java.launch() else summary.notifyInfo(EzCrBundle.msg("coverage.hint.java"))
        }
    }
    private val onlyMissed = JBCheckBox().apply { addActionListener { rebuild() } }

    init {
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

    fun rebuild() {
        val entry = selectedProject()
        val scope = entry?.let(CoverageHistory::scopeOf)
        val paused = entry?.let(coverage::paused) == true
        scopeButton.text = (entry?.displayName() ?: EzCrBundle.msg("projects.all")) + " ▾"
        debug.text = EzCrBundle.msg("coverage.debug")
        refresh.text = EzCrBundle.msg("coverage.refresh")
        clear.text = EzCrBundle.msg("coverage.clear")
        resume.text = EzCrBundle.msg("coverage.resume")
        onlyMissed.text = EzCrBundle.msg("coverage.onlyMissed")
        val activeProjects = summary.activeCoverageProjects()
        debug.isEnabled = launcher != null && coverage.canLaunch() && activeProjects.any { !coverage.paused(it) }
        refresh.isEnabled = if (scope == null) activeProjects.any { coverage.isRecording(CoverageHistory.scopeOf(it)) }
            else coverage.isRecording(scope)
        clear.isEnabled = entry != null && !paused
        resume.isVisible = paused
        val hasBaseline = summary.isComparisonCurrent() && summary.getLatestSummary().hasActiveBaseline
        val problem = coverage.problemKey
        message.text = when {
            launcher == null -> EzCrBundle.msg("coverage.hint.unavailable")
            paused -> EzCrBundle.msg("coverage.paused")
            entry != null && activeProjects.none { it.repoRoot == entry.repoRoot && it.localBranch == entry.localBranch } ->
                EzCrBundle.msg("projects.checkoutHint", entry.localBranch)
            problem != null -> EzCrBundle.msg(problem)
            !summary.isComparisonCurrent() && summary.getLatestSummary().hasActiveBaseline -> EzCrBundle.msg("coverage.error.baselineBusy")
            !hasBaseline -> EzCrBundle.msg("coverage.hint.baseline")
            else -> EzCrBundle.msg("coverage.phase.${coverage.phase.name.lowercase()}")
        }

        message.toolTipText = message.text
        val previous = list.selectedValue?.path
        model.clear()
        var hitCount = 0
        var missedCount = 0
        var unknownCount = 0
        for (snapshot in summary.getLatestSummary().files.takeIf { hasBaseline }.orEmpty()) {
            if (snapshot.lineStates.isEmpty() || (scope != null && snapshot.reviewScopeId != scope)) continue
            val path = EzCrCoverageService.pathOf(snapshot)
            val file = LocalFileSystem.getInstance().findFileByPath(path) ?: continue
            if (file.extension != "java") continue
            val report = coverage.reportFor(file, snapshot.reviewScopeId)
            val changed = snapshot.lineStates.keys
            val hit = changed.count { report?.state(it) == CoverageLine.EXECUTED }
            val missed = changed.filter { report?.state(it) == CoverageLine.MISSED }
            val unknown = changed.size - hit - missed.size
            hitCount += hit
            missedCount += missed.size
            unknownCount += unknown
            if (onlyMissed.isSelected && missed.isEmpty()) continue
            model.addElement(Row(path, snapshot.relativePath, missed.minOrNull() ?: changed.min(), hit, missed.size, unknown))
            if (path == previous) list.selectedIndex = model.size() - 1
        }
        statistics.text = EzCrBundle.msg("coverage.file.stats", hitCount, missedCount, unknownCount)
    }

    private fun openSelected() {
        val row = list.selectedValue ?: return
        val file = LocalFileSystem.getInstance().findFileByPath(row.path) ?: return
        OpenFileDescriptor(project, file, row.line, 0).navigate(true)
    }
}
