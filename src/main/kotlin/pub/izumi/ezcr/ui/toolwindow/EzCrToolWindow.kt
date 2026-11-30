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
import com.intellij.openapi.actionSystem.toolbarLayout.ToolbarLayoutStrategy
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.JBColor
import com.intellij.ui.ListSpeedSearch
import com.intellij.ui.PopupHandler
import com.intellij.ui.SimpleColoredComponent
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TreeSpeedSearch
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import pub.izumi.ezcr.git.EzCrGitService
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.BaselineRefreshProgress
import pub.izumi.ezcr.model.FileChangeType
import pub.izumi.ezcr.model.FileListViewMode
import pub.izumi.ezcr.model.FileReviewSnapshot
import pub.izumi.ezcr.service.EzCrProjectService
import pub.izumi.ezcr.state.EzCrChangeListener
import pub.izumi.ezcr.state.ReviewProject
import pub.izumi.ezcr.state.EzCrRefreshListener
import pub.izumi.ezcr.state.EzCrPreferences
import pub.izumi.ezcr.state.EzCrSettingsService
import pub.izumi.ezcr.ui.ReviewProjectUi
import pub.izumi.ezcr.ui.EzCrColors
import pub.izumi.ezcr.ui.settings.EzCrSettingsConfigurable
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import java.awt.Point
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.DefaultListModel
import javax.swing.GroupLayout
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.ListSelectionModel
import javax.swing.event.TreeExpansionEvent
import javax.swing.event.TreeExpansionListener
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel

class EzCrToolWindowPanel(private val project: Project) : SimpleToolWindowPanel(true, true), Disposable {

    private val listModel = DefaultListModel<FileReviewSnapshot>()
    internal val fileList = JBList(listModel).apply {
        selectionMode = ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
        cellRenderer = FileSnapshotCellRenderer()
    }

    private val treeModel = DefaultTreeModel(DefaultMutableTreeNode(EzCrTreeNodeData.RootNode))
    internal val fileTree = Tree(treeModel).apply {
        isRootVisible = false
        showsRootHandles = true
        selectionModel.selectionMode = TreeSelectionModel.DISCONTIGUOUS_TREE_SELECTION
        cellRenderer = FileTreeCellRenderer()
    }

    private val viewCardLayout = CardLayout()
    private val viewContainer = JPanel(viewCardLayout).apply {
        add(JBScrollPane(fileList), FileListViewMode.LIST.name)
        add(JBScrollPane(fileTree), FileListViewMode.TREE.name)
    }

    internal var currentViewMode: FileListViewMode =
        EzCrPreferences.getInstance().currentState.fileListViewMode
        private set

    private var filterUnreviewedOnly = false
    private val collapsedDirKeys = LinkedHashSet<String>()
    private var isUpdatingTree = false
    private var selectedProject: ReviewProject? = null
    private var checkoutAtSelection: String? = null
    private var displayedProject: ReviewProject? = null
    private var displayedSummary = EzCrProjectService.getInstance(project).getLatestSummary()

    internal val projectButton = object : JButton() {
        override fun getPreferredSize(): Dimension {
            val preferred = super.getPreferredSize()
            return if (compactHeader && branchPairLabel.isVisible) {
                Dimension(minOf(preferred.width, JBUI.scale(144)), preferred.height)
            } else {
                preferred
            }
        }
    }.apply {
        isFocusable = false
        addActionListener { showProjectMenu(this) }
    }
    internal val branchPairLabel = JBLabel()

    private val summaryLabel = JBLabel()
    private val refreshLabel = JBLabel().apply { icon = AnimatedIcon.Default.INSTANCE }
    private val header = JPanel().apply { border = JBUI.Borders.empty(4, 8, 6, 8) }
    private val headerLayout = GroupLayout(header).apply {
        autoCreateGaps = true
        header.layout = this
    }
    private var compactHeader = false

    private val actionToolbar = ActionManager.getInstance()
        .createActionToolbar("EzCR.ToolWindowToolbar", buildToolbarActions(), true).apply {
            targetComponent = this@EzCrToolWindowPanel
            layoutStrategy = ToolbarLayoutStrategy.AUTOLAYOUT_STRATEGY
        }

    init {
        arrangeHeader()
        viewCardLayout.show(viewContainer, currentViewMode.name)

        val mainPanel = JPanel(BorderLayout()).apply {
            add(header, BorderLayout.NORTH)
            add(viewContainer, BorderLayout.CENTER)
        }
        setContent(mainPanel)

        ListSpeedSearch.installOn(fileList) { it.relativePath }
        TreeSpeedSearch.installOn(fileTree, true) { path ->
            when (val data = (path.lastPathComponent as? DefaultMutableTreeNode)?.userObject) {
                is EzCrTreeNodeData.DirectoryNode -> data.displayName
                is EzCrTreeNodeData.FileNode -> data.fileName
                else -> ""
            }
        }

        installListInteractions()
        installTreeInteractions()

        val connection = project.messageBus.connect(this)
        connection.subscribe(EzCrChangeListener.TOPIC, object : EzCrChangeListener {
            override fun onFileListViewModeChanged(mode: FileListViewMode) {
                applyViewMode(mode)
            }

            override fun onEditorHighlightingChanged() {
                actionToolbar.updateActionsAsync()
            }

            override fun onReviewSummaryUpdated() {
                rebuildView()
            }

            override fun onSettingsChanged() {
                rebuildView()
            }

            override fun onLanguageChanged() {
                rebuildView()
                actionToolbar.updateActionsAsync()
            }
        })
        connection.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
            override fun selectionChanged(event: FileEditorManagerEvent) {
                actionToolbar.updateActionsAsync()
            }
        })
        connection.subscribe(EzCrRefreshListener.TOPIC, EzCrRefreshListener(::renderRefreshProgress))

        rebuildView()
    }

    override fun doLayout() {
        val compact = width < JBUI.scale(700)
        if (compactHeader != compact) {
            compactHeader = compact
            arrangeHeader()
        }
        super.doLayout()
    }

    private fun arrangeHeader() = with(headerLayout) {
        val horizontal = createParallelGroup()
        val vertical = createSequentialGroup()
        val toolbar = actionToolbar.component

        fun row(vararg components: JComponent) {
            val across = createSequentialGroup()
            val down = createParallelGroup(GroupLayout.Alignment.CENTER)
            for (component in components) {
                val maxWidth = when (component) {
                    projectButton, summaryLabel, refreshLabel -> GroupLayout.PREFERRED_SIZE
                    else -> Short.MAX_VALUE.toInt()
                }
                val minWidth = when {
                    !compactHeader && component === toolbar -> GroupLayout.PREFERRED_SIZE
                    component === projectButton -> JBUI.scale(72)
                    else -> 0
                }
                across.addComponent(component, minWidth, GroupLayout.DEFAULT_SIZE, maxWidth)
                down.addComponent(component, GroupLayout.PREFERRED_SIZE, GroupLayout.PREFERRED_SIZE, GroupLayout.PREFERRED_SIZE)
            }
            horizontal.addGroup(across)
            vertical.addGroup(down)
        }

        if (compactHeader) {
            row(projectButton, branchPairLabel)
            row(toolbar)
        } else {
            row(projectButton, branchPairLabel, toolbar)
        }
        row(summaryLabel, refreshLabel)
        setHorizontalGroup(horizontal)
        setVerticalGroup(vertical)
    }

    private fun buildToolbarActions(): DefaultActionGroup {
        val group = DefaultActionGroup()

        group.add(object : AnAction(
            { EzCrBundle.msg("tw.refresh") },
            AllIcons.Actions.Refresh
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = displayedSummary.hasActiveBaseline
            }

            override fun actionPerformed(e: AnActionEvent) {
                EzCrProjectService.getInstance(project).scheduleFullRefresh(10)
            }
        })

        group.add(object : AnAction(
            { EzCrBundle.msg("tw.locateCurrentFile") },
            AllIcons.General.Locate
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

            override fun update(e: AnActionEvent) {
                e.presentation.text = EzCrBundle.msg("tw.locateCurrentFile")
                e.presentation.description = EzCrBundle.msg("tw.locateCurrentFile.desc")
                e.presentation.isEnabled = currentEditorSnapshotInView() != null
            }

            override fun actionPerformed(e: AnActionEvent) {
                currentEditorSnapshotInView()?.let(::locateFile)
            }
        })

        group.add(ActionManager.getInstance().getAction("EzCR.ToggleReviewHighlighting"))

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
                e.presentation.isEnabled = displayedSummary.unreviewedUnits > 0
            }

            override fun actionPerformed(e: AnActionEvent) {
                displayedSummary.files.firstOrNull { it.unreviewedUnits > 0 }?.let {
                    EzCrProjectService.getInstance(project).openSnapshotAndJumpToUnreviewed(it)
                }
            }
        })

        group.addSeparator()

        group.add(object : ToggleAction(
            { EzCrBundle.msg("tw.viewMode.list") },
            AllIcons.Actions.ListFiles
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                super.update(e)
                e.presentation.description = EzCrBundle.msg("tw.viewMode.list.desc")
            }

            override fun isSelected(e: AnActionEvent): Boolean = currentViewMode == FileListViewMode.LIST
            override fun setSelected(e: AnActionEvent, state: Boolean) {
                if (state) {
                    switchViewMode(FileListViewMode.LIST)
                }
            }
        })

        group.add(object : ToggleAction(
            { EzCrBundle.msg("tw.viewMode.tree") },
            AllIcons.Actions.ShowAsTree
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                super.update(e)
                e.presentation.description = EzCrBundle.msg("tw.viewMode.tree.desc")
            }

            override fun isSelected(e: AnActionEvent): Boolean = currentViewMode == FileListViewMode.TREE
            override fun setSelected(e: AnActionEvent, state: Boolean) {
                if (state) {
                    switchViewMode(FileListViewMode.TREE)
                }
            }
        })

        group.add(object : AnAction(
            { EzCrBundle.msg("tw.tree.expandAll") },
            AllIcons.Actions.Expandall
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                e.presentation.isVisible = currentViewMode == FileListViewMode.TREE
                e.presentation.isEnabled = hasTreeDirectories()
            }

            override fun actionPerformed(e: AnActionEvent) {
                expandAllTreeDirectories()
            }
        })

        group.add(object : AnAction(
            { EzCrBundle.msg("tw.tree.collapseAll") },
            AllIcons.Actions.Collapseall
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                e.presentation.isVisible = currentViewMode == FileListViewMode.TREE
                e.presentation.isEnabled = hasTreeDirectories()
            }

            override fun actionPerformed(e: AnActionEvent) {
                collapseAllTreeDirectories()
            }
        })

        group.addSeparator()

        group.add(object : AnAction(
            { EzCrBundle.msg("tw.markSelectedFiles") },
            AllIcons.Actions.Checked
        ), DumbAware {
            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = getSelectedSnapshots().any { !it.isFullyReviewed }
            }

            override fun actionPerformed(e: AnActionEvent) {
                val selected = getSelectedSnapshots()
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
                e.presentation.isEnabled = getSelectedSnapshots().any { it.reviewedUnits > 0 }
            }

            override fun actionPerformed(e: AnActionEvent) {
                val selected = getSelectedSnapshots()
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
                e.presentation.isEnabled = displayedSummary.reviewedUnits > 0
            }

            override fun actionPerformed(e: AnActionEvent) {
                chooseActiveProject()?.let { ReviewProjectUi.confirmReset(project, it) }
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

    internal fun switchViewMode(mode: FileListViewMode) {
        EzCrPreferences.getInstance().setFileListViewMode(mode)
    }

    private fun applyViewMode(mode: FileListViewMode) {
        if (currentViewMode == mode) return
        val selectedFileKeys = getSelectedSnapshots()
            .map { EzCrFileTreeBuilder.snapshotKey(it) }
            .toSet()

        currentViewMode = mode
        viewCardLayout.show(viewContainer, mode.name)
        rebuildView(
            overrideSelectedFileKeys = selectedFileKeys,
            revealSelectedFilesInTree = mode == FileListViewMode.TREE
        )
    }

    internal fun getSelectedSnapshots(): List<FileReviewSnapshot> {
        return when (currentViewMode) {
            FileListViewMode.LIST -> fileList.selectedValuesList
            FileListViewMode.TREE -> getSelectedTreeSnapshots()
        }
    }

    private fun currentEditorSnapshotInView(): FileReviewSnapshot? {
        if (!displayedSummary.hasActiveBaseline || !displayedSummary.baselineValid) return null
        val file = FileEditorManager.getInstance(project).selectedFiles.firstOrNull() ?: return null
        val snapshot = EzCrProjectService.getInstance(project).getSnapshotForVirtualFile(file) ?: return null
        if (filterUnreviewedOnly && snapshot.isFullyReviewed) return null
        if (displayedProject?.repoRoot?.let { it != snapshot.repoRootPath } == true) return null
        return snapshot
    }

    private fun locateFile(snapshot: FileReviewSnapshot) {
        val key = EzCrFileTreeBuilder.snapshotKey(snapshot)
        when (currentViewMode) {
            FileListViewMode.LIST -> {
                val index = (0 until listModel.size).firstOrNull {
                    EzCrFileTreeBuilder.snapshotKey(listModel.getElementAt(it)) == key
                } ?: return
                fileList.selectedIndex = index
                fileList.ensureIndexIsVisible(index)
            }
            FileListViewMode.TREE -> {
                val root = treeModel.root as DefaultMutableTreeNode
                val path = EzCrFileTreeBuilder.findPathsByKeys(root, setOf(key)).firstOrNull() ?: return
                fileTree.scrollPathToVisible(path)
                fileTree.selectionPath = path
            }
        }
    }

    private fun getSelectedTreeSnapshots(): List<FileReviewSnapshot> {
        val selectedNodes = fileTree.selectionPaths
            ?.mapNotNull { it.lastPathComponent as? DefaultMutableTreeNode }
            ?: return emptyList()
        return EzCrFileTreeBuilder.collectSnapshots(selectedNodes)
    }

    private fun hasTreeDirectories(): Boolean {
        val root = treeModel.root as? DefaultMutableTreeNode ?: return false
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i) as? DefaultMutableTreeNode ?: continue
            if (child.userObject is EzCrTreeNodeData.DirectoryNode) return true
        }
        return false
    }

    internal fun expandAllTreeDirectories() {
        val root = treeModel.root as? DefaultMutableTreeNode ?: return
        collapsedDirKeys.clear()
        isUpdatingTree = true
        try {
            applyTreeExpansionState(root)
        } finally {
            isUpdatingTree = false
        }
    }

    internal fun collapseAllTreeDirectories() {
        val root = treeModel.root as? DefaultMutableTreeNode ?: return
        collapsedDirKeys.addAll(EzCrFileTreeBuilder.collectAllDirectoryKeys(root))
        isUpdatingTree = true
        try {
            val dirPaths = ArrayList<TreePath>()
            fun collectPostOrder(node: DefaultMutableTreeNode) {
                for (i in 0 until node.childCount) {
                    val child = node.getChildAt(i) as? DefaultMutableTreeNode ?: continue
                    if (child.userObject is EzCrTreeNodeData.DirectoryNode) {
                        collectPostOrder(child)
                        dirPaths.add(TreePath(child.path))
                    }
                }
            }
            collectPostOrder(root)
            for (path in dirPaths) {
                fileTree.collapsePath(path)
            }
        } finally {
            isUpdatingTree = false
        }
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

                val singleSnapshot = selected.singleOrNull()
                showSnapshotPopupMenu(comp, x, y, singleSnapshot, selected)
            }
        })
    }

    private fun installTreeInteractions() {
        fileTree.addTreeExpansionListener(object : TreeExpansionListener {
            override fun treeExpanded(event: TreeExpansionEvent) {
                if (isUpdatingTree) return
                val dir = (event.path.lastPathComponent as? DefaultMutableTreeNode)
                    ?.userObject as? EzCrTreeNodeData.DirectoryNode ?: return
                collapsedDirKeys.remove(dir.key)
            }

            override fun treeCollapsed(event: TreeExpansionEvent) {
                if (isUpdatingTree) return
                val dir = (event.path.lastPathComponent as? DefaultMutableTreeNode)
                    ?.userObject as? EzCrTreeNodeData.DirectoryNode ?: return
                collapsedDirKeys.add(dir.key)
            }
        })

        fileTree.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2 && e.button == MouseEvent.BUTTON1) {
                    val path = getTreePathAt(e.x, e.y) ?: return
                    val node = path.lastPathComponent as? DefaultMutableTreeNode ?: return
                    val fileNode = node.userObject as? EzCrTreeNodeData.FileNode ?: return
                    EzCrProjectService.getInstance(project).openSnapshotAndJumpToUnreviewed(fileNode.snapshot)
                }
            }
        })

        fileTree.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER) {
                    val paths = fileTree.selectionPaths
                    if (paths == null || paths.size != 1) return
                    val path = paths.first()
                    val node = path.lastPathComponent as? DefaultMutableTreeNode ?: return
                    when (val data = node.userObject) {
                        is EzCrTreeNodeData.FileNode -> {
                            EzCrProjectService.getInstance(project).openSnapshotAndJumpToUnreviewed(data.snapshot)
                        }
                        is EzCrTreeNodeData.DirectoryNode -> {
                            if (fileTree.isExpanded(path)) {
                                fileTree.collapsePath(path)
                            } else {
                                fileTree.expandPath(path)
                            }
                        }
                        else -> {}
                    }
                }
            }
        })

        fileTree.addMouseListener(object : PopupHandler() {
            override fun invokePopup(comp: Component, x: Int, y: Int) {
                val clickedPath = getTreePathAt(x, y)
                if (clickedPath != null && !fileTree.isPathSelected(clickedPath)) {
                    fileTree.selectionPath = clickedPath
                }
                val selectedSnapshots = getSelectedTreeSnapshots()
                if (selectedSnapshots.isEmpty()) return

                val singleFileSnapshot = fileTree.selectionPaths
                    ?.takeIf { it.size == 1 }
                    ?.firstOrNull()
                    ?.lastPathComponent
                    ?.let { it as? DefaultMutableTreeNode }
                    ?.userObject
                    ?.let { it as? EzCrTreeNodeData.FileNode }
                    ?.snapshot

                showSnapshotPopupMenu(comp, x, y, singleFileSnapshot, selectedSnapshots)
            }
        })
    }

    private fun getTreePathAt(x: Int, y: Int): TreePath? {
        val row = fileTree.getClosestRowForLocation(x, y)
        if (row < 0) return null
        val bounds = fileTree.getRowBounds(row) ?: return null
        if (y < bounds.y || y >= bounds.y + bounds.height) return null
        return fileTree.getPathForRow(row)
    }

    private fun showSnapshotPopupMenu(
        comp: Component,
        x: Int,
        y: Int,
        singleFileSnapshot: FileReviewSnapshot?,
        selectedSnapshots: List<FileReviewSnapshot>
    ) {
        val popupGroup = DefaultActionGroup().apply {
            if (singleFileSnapshot != null) {
                add(object : AnAction(EzCrBundle.msg("tw.jumpFirstUnreviewed")) {
                    override fun actionPerformed(e: AnActionEvent) {
                        EzCrProjectService.getInstance(project).openSnapshotAndJumpToUnreviewed(singleFileSnapshot)
                    }
                })
                add(object : AnAction(EzCrBundle.msg("tw.openDiff")) {
                    override fun actionPerformed(e: AnActionEvent) {
                        EzCrProjectService.getInstance(project).openDiffWithBase(singleFileSnapshot)
                    }
                })
                addSeparator()
            }
            add(object : AnAction(EzCrBundle.msg("tw.markSelectedFiles")) {
                override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
                override fun update(e: AnActionEvent) {
                    e.presentation.isEnabled = selectedSnapshots.any { !it.isFullyReviewed }
                }

                override fun actionPerformed(e: AnActionEvent) {
                    EzCrProjectService.getInstance(project).setSnapshotsReviewed(selectedSnapshots, reviewed = true)
                }
            })
            add(object : AnAction(EzCrBundle.msg("tw.releaseSelectedFiles")) {
                override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
                override fun update(e: AnActionEvent) {
                    e.presentation.isEnabled = selectedSnapshots.any { it.reviewedUnits > 0 }
                }

                override fun actionPerformed(e: AnActionEvent) {
                    EzCrProjectService.getInstance(project).setSnapshotsReviewed(selectedSnapshots, reviewed = false)
                }
            })
        }

        val popupMenu = ActionManager.getInstance()
            .createActionPopupMenu("EzCR.FileListPopup", popupGroup)
        popupMenu.component.show(comp, x, y)
    }

    internal fun projectMenu() = ReviewProjectUi.projectMenu(project, displayedProject, ::selectProject)

    private fun selectProject(entry: ReviewProject?) {
        selectedProject = entry
        checkoutAtSelection = entry?.let { selection ->
            EzCrGitService.getInstance(project).getRepositories().find { it.root.path == selection.repoRoot }?.currentBranchName
        }
        rebuildView()
    }

    private fun chooseActiveProject(): ReviewProject? {
        displayedProject?.let { return it }
        val repos = EzCrGitService.getInstance(project).getRepositories().filter { ReviewProjectUi.active(project, it) != null }
        return ReviewProjectUi.chooseRepository(project, repos)?.let { ReviewProjectUi.active(project, it) }
    }

    private fun showProjectMenu(anchor: JComponent) {
        val popup = JBPopupFactory.getInstance().createActionGroupPopup(
            EzCrBundle.msg("projects.select"),
            projectMenu(),
            DataContext.EMPTY_CONTEXT,
            JBPopupFactory.ActionSelectionAid.SPEEDSEARCH,
            true
        )
        popup.show(RelativePoint.getSouthWestOf(anchor))
    }

    private fun clearViews(emptyText: String) {
        fileList.emptyText.text = emptyText
        fileTree.emptyText.text = emptyText
        listModel.clear()
        isUpdatingTree = true
        try {
            treeModel.setRoot(DefaultMutableTreeNode(EzCrTreeNodeData.RootNode))
        } finally {
            isUpdatingTree = false
        }
    }

    internal fun rebuildView(
        overrideSelectedFileKeys: Set<String>? = null,
        revealSelectedFilesInTree: Boolean = false
    ) {
        try {
            rebuildViewContent(overrideSelectedFileKeys, revealSelectedFilesInTree)
            summaryLabel.toolTipText = summaryLabel.text.takeIf(String::isNotEmpty)
            renderRefreshProgress(EzCrProjectService.getInstance(project).refreshProgress)
        } finally {
            actionToolbar.updateActionsAsync()
        }
    }

    private fun rebuildViewContent(
        overrideSelectedFileKeys: Set<String>?,
        revealSelectedFilesInTree: Boolean
    ) {
        val service = EzCrProjectService.getInstance(project)
        val settings = EzCrSettingsService.getInstance(project)
        val repos = EzCrGitService.getInstance(project).getRepositories()
        val requested = selectedProject
        if (requested != null) {
            val checkout = repos.find { it.root.path == requested.repoRoot }?.currentBranchName
            selectedProject = if (checkout == checkoutAtSelection) settings.projectFor(requested.repoRoot, requested.localBranch) else null
        }
        val checkedOut = repos.mapNotNull { settings.projectFor(it.root.path, it.currentBranchName) }
        val entry = selectedProject ?: checkedOut.singleOrNull()
        val repo = repos.find { it.root.path == entry?.repoRoot }
        val summary = if (entry != null && service.isComparisonCurrent()) service.summaryForProject(entry, repo) else service.getLatestSummary()
        if (entry != displayedProject) {
            collapsedDirKeys.clear()
            fileList.clearSelection()
            fileTree.clearSelection()
        }
        displayedProject = entry
        displayedSummary = summary
        val label = entry?.displayName() ?: EzCrBundle.msg(if (checkedOut.size > 1) "projects.all" else "projects.select")
        projectButton.text = "$label ▾"
        projectButton.toolTipText = entry?.let { "${it.displayName()} · ${it.repoRoot}" } ?: EzCrBundle.msg("projects.select")
        projectButton.isEnabled = repos.isNotEmpty() || settings.currentState.reviewProjects.isNotEmpty()
        branchPairLabel.isVisible = entry != null
        branchPairLabel.text = entry?.branchPair().orEmpty()
        branchPairLabel.toolTipText = entry?.let {
            EzCrBundle.msg("projects.pairHint", it.localBranch, it.baseline.labelAt(summary.baseCommitShort))
        }
        if (!service.isComparisonCurrent()) {
            summaryLabel.text = ""
            clearViews("")
            return
        }

        if (!summary.hasGitRepo && entry == null) {
            summaryLabel.text = EzCrBundle.msg("tw.summary.noRepo")
            summaryLabel.foreground = JBColor.GRAY
            clearViews("")
            return
        }

        if (!summary.hasActiveBaseline) {
            summaryLabel.text = summary.inactiveHint.ifEmpty { EzCrBundle.msg("tw.summary.noBaseline") }
            summaryLabel.foreground = JBColor.GRAY
            clearViews(if (entry == null) EzCrBundle.msg("tw.empty.noBaseline") else "")
            return
        }

        val missing = summary.unresolvedProjects.joinToString()
        if (!summary.baselineValid) {
            summaryLabel.text = EzCrBundle.msg("projects.unresolved", missing)
            summaryLabel.foreground = EzCrColors.BADGE_DELETED_FG
            clearViews("")
            return
        }

        if (summary.totalFiles == 0) {
            summaryLabel.text = if (missing.isEmpty()) EzCrBundle.msg("tw.summary.clean", summary.baselineLabel)
                else EzCrBundle.msg("projects.unresolved", missing)
            summaryLabel.foreground = JBColor.foreground()
            clearViews(if (missing.isEmpty()) EzCrBundle.msg("tw.empty.clean", summary.baselineLabel) else "")
            return
        }

        val reviewProgress = if (currentViewMode == FileListViewMode.LIST) {
            EzCrBundle.msg("tw.summary.progress", summary.reviewedUnits, summary.totalUnits, summary.reviewedFiles, summary.totalFiles)
        } else {
            null
        }
        val unresolved = missing.takeIf(String::isNotEmpty)?.let { EzCrBundle.msg("projects.unresolved", it) }
        summaryLabel.text = listOfNotNull(reviewProgress, unresolved).joinToString(" · ")
        summaryLabel.foreground = if (summary.unreviewedUnits == 0) EzCrColors.BADGE_REVIEWED_FG else JBColor.foreground()

        val visibleFiles = if (filterUnreviewedOnly) {
            summary.files.filter { !it.isFullyReviewed }
        } else {
            summary.files
        }

        val emptyText = if (filterUnreviewedOnly && summary.totalFiles > 0) {
            EzCrBundle.msg("tw.empty.allReviewedFiltered")
        } else {
            EzCrBundle.msg("tw.empty.clean", summary.baselineLabel)
        }
        fileList.emptyText.text = emptyText
        fileTree.emptyText.text = emptyText

        when (currentViewMode) {
            FileListViewMode.LIST -> {
                val selectedFileKeys = overrideSelectedFileKeys
                    ?: fileList.selectedValuesList.map { EzCrFileTreeBuilder.snapshotKey(it) }.toSet()
                rebuildListModel(visibleFiles, selectedFileKeys)
            }
            FileListViewMode.TREE -> {
                val selectedFileKeys: Set<String>
                val selectedDirKeys: Set<String>
                if (overrideSelectedFileKeys != null) {
                    selectedFileKeys = overrideSelectedFileKeys
                    selectedDirKeys = emptySet()
                } else {
                    val fileKeys = LinkedHashSet<String>()
                    val dirKeys = LinkedHashSet<String>()
                    fileTree.selectionPaths?.forEach { path ->
                        when (val data = (path.lastPathComponent as? DefaultMutableTreeNode)?.userObject) {
                            is EzCrTreeNodeData.FileNode -> fileKeys.add(data.key)
                            is EzCrTreeNodeData.DirectoryNode -> dirKeys.add(data.key)
                            else -> {}
                        }
                    }
                    selectedFileKeys = fileKeys
                    selectedDirKeys = dirKeys
                }
                rebuildTreeModel(visibleFiles, selectedFileKeys, selectedDirKeys, revealSelectedFilesInTree)
            }
        }
    }

    private fun rebuildListModel(
        visibleFiles: List<FileReviewSnapshot>,
        selectedFileKeys: Set<String>
    ) {
        listModel.clear()
        val indicesToSelect = ArrayList<Int>()
        listModel.addAll(visibleFiles)
        visibleFiles.forEachIndexed { idx, snap ->
            if (EzCrFileTreeBuilder.snapshotKey(snap) in selectedFileKeys) {
                indicesToSelect.add(idx)
            }
        }
        if (indicesToSelect.isNotEmpty()) {
            fileList.selectedIndices = indicesToSelect.toIntArray()
        }
    }

    private fun rebuildTreeModel(
        visibleFiles: List<FileReviewSnapshot>,
        selectedFileKeys: Set<String>,
        selectedDirKeys: Set<String>,
        revealSelectedFiles: Boolean
    ) {
        val newRoot = EzCrFileTreeBuilder.buildRoot(visibleFiles)
        if (revealSelectedFiles && selectedFileKeys.isNotEmpty()) {
            val paths = EzCrFileTreeBuilder.findPathsByKeys(newRoot, selectedFileKeys)
            for (path in paths) {
                for (component in path.path) {
                    val dir = (component as? DefaultMutableTreeNode)?.userObject as? EzCrTreeNodeData.DirectoryNode
                    if (dir != null) {
                        collapsedDirKeys.remove(dir.key)
                    }
                }
            }
        }

        isUpdatingTree = true
        try {
            treeModel.setRoot(newRoot)
            applyTreeExpansionState(newRoot)
            val pathsToSelect = EzCrFileTreeBuilder.findPathsByKeys(newRoot, selectedFileKeys, selectedDirKeys)
            if (pathsToSelect.isNotEmpty()) {
                fileTree.selectionPaths = pathsToSelect.toTypedArray()
            }
        } finally {
            isUpdatingTree = false
        }
    }

    private fun applyTreeExpansionState(root: DefaultMutableTreeNode) {
        fun expandVisibleDirs(node: DefaultMutableTreeNode) {
            for (i in 0 until node.childCount) {
                val child = node.getChildAt(i) as? DefaultMutableTreeNode ?: continue
                val dir = child.userObject as? EzCrTreeNodeData.DirectoryNode ?: continue
                if (dir.key !in collapsedDirKeys) {
                    fileTree.expandPath(TreePath(child.path))
                    expandVisibleDirs(child)
                }
            }
        }
        expandVisibleDirs(root)
    }

    private fun renderRefreshProgress(progress: BaselineRefreshProgress?) {
        summaryLabel.isVisible = progress == null && summaryLabel.text.isNotEmpty()
        refreshLabel.isVisible = progress != null
        if (progress == null) return

        val total = progress.totalFiles
        if (total == null) {
            refreshLabel.text = EzCrBundle.msg("tw.refresh.scanning", EzCrBundle.baselineLabel(progress))
            refreshLabel.toolTipText = refreshLabel.text
        } else {
            refreshLabel.text = EzCrBundle.msg("tw.refresh.files", progress.processedFiles, total)
            refreshLabel.toolTipText = EzCrBundle.msg("tw.refresh.comparing", EzCrBundle.baselineLabel(progress))
        }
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
            appendFileSnapshotPresentation(value, selected, FileListViewMode.LIST)
        }
    }

    private class FileTreeCellRenderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(
            tree: JTree,
            value: Any?,
            selected: Boolean,
            expanded: Boolean,
            leaf: Boolean,
            row: Int,
            hasFocus: Boolean
        ) {
            val node = value as? DefaultMutableTreeNode ?: return
            ipad = JBUI.insets(2, 4)

            when (val data = node.userObject) {
                is EzCrTreeNodeData.DirectoryNode -> {
                    icon = if (data.isRepoRoot) AllIcons.Vcs.Folders else AllIcons.Nodes.Folder
                    append(data.displayName, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                    append(
                        "  ${EzCrBundle.msg("tw.tree.fileCount", data.totalFiles)}",
                        SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES
                    )
                    if (data.isFullyReviewed) {
                        append(
                            "  [${EzCrBundle.msg("tw.file.reviewedBadge", data.reviewedUnits, data.totalUnits)}]",
                            SimpleTextAttributes(
                                SimpleTextAttributes.STYLE_PLAIN,
                                if (selected) null else EzCrColors.BADGE_REVIEWED_FG
                            )
                        )
                    } else {
                        append(
                            "  [${EzCrBundle.msg("tw.tree.pendingBadge", data.reviewedUnits, data.totalUnits)}]",
                            SimpleTextAttributes(
                                SimpleTextAttributes.STYLE_BOLD,
                                if (selected) null else EzCrColors.BADGE_UNREVIEWED_FG
                            )
                        )
                    }
                }
                is EzCrTreeNodeData.FileNode -> {
                    icon = fileIconFor(data.fileName)
                    appendFileSnapshotPresentation(data.snapshot, selected, FileListViewMode.TREE)
                }
                else -> {}
            }
        }

        private fun fileIconFor(fileName: String): Icon? {
            if (ApplicationManager.getApplication() == null) return null
            return FileTypeManager.getInstance().getFileTypeByFileName(fileName).icon
        }
    }
}

private fun SimpleColoredComponent.appendFileSnapshotPresentation(
    value: FileReviewSnapshot,
    selected: Boolean,
    viewMode: FileListViewMode
) {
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
    append("  ")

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
            val badgeKey = if (viewMode == FileListViewMode.TREE) "tw.tree.pendingBadge" else "tw.file.pendingBadge"
            append(
                "[${EzCrBundle.msg(badgeKey, value.reviewedUnits, value.totalReviewableUnits)}]",
                SimpleTextAttributes(
                    SimpleTextAttributes.STYLE_BOLD,
                    if (selected) null else EzCrColors.BADGE_UNREVIEWED_FG
                )
            )
        }
    }

    if (viewMode == FileListViewMode.LIST && parentDir.isNotEmpty()) {
        append("  $parentDir", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
    }

    if (value.oldRelativePath != null) {
        append("  (← ${value.oldRelativePath})", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
    }

    append(
        "   +${value.addedLinesCount} / -${value.deletedLinesCount}  ",
        SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES
    )
}
