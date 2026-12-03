package pub.izumi.ezcr.ui.toolwindow

import com.intellij.icons.AllIcons
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.ui.ColorUtil
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import pub.izumi.ezcr.i18n.EzCrBundle
import pub.izumi.ezcr.model.FileChangeType
import pub.izumi.ezcr.model.FileReviewSnapshot
import pub.izumi.ezcr.ui.EzCrColors
import java.awt.BorderLayout
import java.awt.Component
import java.awt.GridLayout
import java.awt.font.TextAttribute
import javax.swing.DefaultListCellRenderer
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.ListCellRenderer
import javax.swing.SwingConstants
import javax.swing.tree.DefaultMutableTreeNode

private fun reviewCount(reviewed: Int, total: Int): String {
    val marker = when {
        reviewed == 0 -> "○"
        reviewed == total -> "✓"
        else -> "◐"
    }
    return "$marker  ${EzCrBundle.msg("tw.reviewCount", reviewed, total)}"
}

private fun FileReviewSnapshot.diffCounts(): String = listOfNotNull(
    "+$addedLinesCount".takeIf { addedLinesCount > 0 },
    "−$deletedLinesCount".takeIf { deletedLinesCount > 0 }
).joinToString("  ")

private fun FileReviewSnapshot.pathHint(): String {
    val path = "${repoRootPath.trimEnd('/')}/$relativePath"
    return if (oldRelativePath == null) path else "$path  (← $oldRelativePath)"
}

private fun fileIcon(fileName: String) = FileTypeManager.getInstance().getFileTypeByFileName(fileName).icon

internal class FileSnapshotCellRenderer : JPanel(BorderLayout(JBUI.scale(8), 0)), ListCellRenderer<FileReviewSnapshot> {
    private val defaults = DefaultListCellRenderer()
    private val fileName = JLabel()
    private val context = JLabel()
    private val count = JLabel("", SwingConstants.TRAILING)
    private val delta = JLabel("", SwingConstants.TRAILING)
    private val iconLabel = JLabel()
    private val padding = JBUI.Borders.empty(3, 8)

    init {
        fun column(top: JLabel, bottom: JLabel) = JPanel(GridLayout(2, 1)).apply {
            isOpaque = false
            top.putClientProperty("html.disable", true)
            bottom.putClientProperty("html.disable", true)
            add(top)
            add(bottom)
        }

        add(iconLabel, BorderLayout.LINE_START)
        add(column(fileName, context), BorderLayout.CENTER)
        add(column(count, delta), BorderLayout.LINE_END)
    }

    override fun getListCellRendererComponent(
        list: JList<out FileReviewSnapshot>, value: FileReviewSnapshot, index: Int, isSelected: Boolean, cellHasFocus: Boolean
    ): Component {
        val native = defaults.getListCellRendererComponent(list, "", index, isSelected, cellHasFocus) as JLabel
        if (componentOrientation != list.componentOrientation) applyComponentOrientation(list.componentOrientation)
        background = native.background
        border = JBUI.Borders.compound(native.border, padding)

        val name = value.relativePath.substringAfterLast('/')
        val directory = value.relativePath.substringBeforeLast('/', "")
        val change = when (value.changeType) {
            FileChangeType.ADDED -> EzCrBundle.msg("change.added")
            FileChangeType.MODIFIED -> EzCrBundle.msg("change.modified")
            FileChangeType.DELETED -> EzCrBundle.msg("change.deleted")
            FileChangeType.RENAMED -> EzCrBundle.msg("change.renamed")
            FileChangeType.UNCHANGED -> ""
        }
        iconLabel.icon = fileIcon(name)
        fileName.text = name
        fileName.foreground = native.foreground
        fileName.font = if (value.changeType == FileChangeType.DELETED) {
            list.font.deriveFont(mapOf(TextAttribute.STRIKETHROUGH to TextAttribute.STRIKETHROUGH_ON))
        } else list.font
        context.text = listOf(change, directory).filter(String::isNotEmpty).joinToString(" · ")
        count.text = reviewCount(value.reviewedUnits, value.totalReviewableUnits)
        count.font = list.font
        count.foreground = when {
            isSelected -> native.foreground
            value.isFullyReviewed -> EzCrColors.BADGE_REVIEWED_FG
            else -> EzCrColors.BADGE_UNREVIEWED_FG
        }
        delta.text = value.diffCounts()
        val secondary = UIUtil.getContextHelpForeground()
        context.foreground = if (!isSelected && ColorUtil.getContrast(secondary, native.background) >= 4.5) {
            secondary
        } else {
            native.foreground
        }
        context.font = JBUI.Fonts.smallFont()
        delta.foreground = context.foreground
        delta.font = context.font
        toolTipText = value.pathHint()
        val progress = EzCrBundle.msg("tw.file.progress", value.reviewedUnits, value.totalReviewableUnits)
        getAccessibleContext().accessibleName = listOf(toolTipText, change, progress, delta.text)
            .filter(String::isNotEmpty).joinToString(", ")
        return this
    }
}

internal class FileTreeCellRenderer : ColoredTreeCellRenderer() {
    override fun customizeCellRenderer(
        tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean
    ) {
        val node = value as? DefaultMutableTreeNode ?: return
        ipad = JBUI.insets(2, 4)
        toolTipText = null

        fun appendProgress(reviewed: Int, total: Int, fullyReviewed: Boolean) {
            val color = if (fullyReviewed) EzCrColors.BADGE_REVIEWED_FG else EzCrColors.BADGE_UNREVIEWED_FG
            append("   ${reviewCount(reviewed, total)}", SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, if (selected) null else color))
        }

        when (val data = node.userObject) {
            is EzCrTreeNodeData.DirectoryNode -> {
                icon = if (data.isRepoRoot) AllIcons.Vcs.Folders else AllIcons.Nodes.Folder
                append(data.displayName, SimpleTextAttributes.REGULAR_ATTRIBUTES)
                appendProgress(data.reviewedUnits, data.totalUnits, data.isFullyReviewed)
                append("   ${EzCrBundle.msg("tw.tree.fileCount", data.totalFiles)}", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
            }
            is EzCrTreeNodeData.FileNode -> {
                val snapshot = data.snapshot
                icon = fileIcon(data.fileName)
                val style = if (snapshot.changeType == FileChangeType.DELETED) SimpleTextAttributes.STYLE_STRIKEOUT
                    else SimpleTextAttributes.STYLE_PLAIN
                append(data.fileName, SimpleTextAttributes(style, null))
                appendProgress(snapshot.reviewedUnits, snapshot.totalReviewableUnits, snapshot.isFullyReviewed)
                val counts = snapshot.diffCounts()
                if (counts.isNotEmpty()) append("   $counts", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
                snapshot.oldRelativePath?.let { append("   ← $it", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES) }
                toolTipText = snapshot.pathHint()
            }
        }
    }
}
