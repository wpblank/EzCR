package pub.izumi.ezcr.i18n

import com.intellij.DynamicBundle
import com.intellij.openapi.application.ApplicationManager
import pub.izumi.ezcr.model.BaselineRefreshProgress
import pub.izumi.ezcr.model.UiLanguage
import pub.izumi.ezcr.state.EzCrPreferences
import java.text.MessageFormat
import java.util.Locale
import java.util.function.Supplier

/** Bilingual EzCR messages, using the IDE's active UI language unless overridden. */
object EzCrBundle {

    fun msg(key: String, vararg params: Any): String {
        val preference = ApplicationManager.getApplication()?.getService(EzCrPreferences::class.java)
            ?.currentState?.language ?: UiLanguage.AUTO
        return msg(preference, key, *params)
    }

    internal fun msg(preference: UiLanguage, key: String, vararg params: Any): String {
        val language = if (preference == UiLanguage.AUTO) languageForIde(DynamicBundle.getLocale()) else preference
        val chinese = language == UiLanguage.ZH_CN
        val table = if (chinese) ZH_MESSAGES else EN_MESSAGES
        val pattern = table[key] ?: EN_MESSAGES[key] ?: key
        return if (params.isEmpty()) pattern
        else MessageFormat(pattern, if (chinese) Locale.SIMPLIFIED_CHINESE else Locale.ENGLISH).format(params)
    }

    internal fun languageForIde(locale: Locale): UiLanguage =
        if (locale.language == Locale.CHINESE.language) UiLanguage.ZH_CN else UiLanguage.EN

    internal fun pointer(key: String): Supplier<String> = Supplier { msg(key) }

    internal fun baselineLabel(progress: BaselineRefreshProgress): String =
        progress.baseline?.label() ?: msg("projects.count", progress.projectCount)

    fun isDefaultProjectName(name: String): Boolean =
        listOf(ZH_MESSAGES, EN_MESSAGES).any { name.equals(it["projects.default"], ignoreCase = true) }

    private val ZH_MESSAGES: Map<String, String> = mapOf(
        // General
        "plugin.name" to "EzCR 代码 Review",
        "toolwindow.title" to "EzCR Review",

        // Comparison Mode & Language
        "lang.zh" to "简体中文",
        "lang.en" to "English",
        "lang.auto" to "跟随 IDE 语言",

        // Git History & Baseline Creation Actions
        "projects.title" to "管理 Review 项目",
        "projects.select" to "选择项目",
        "projects.all" to "全部活动项目",
        "projects.create" to "为 {0} 创建项目",
        "projects.pairHint" to "开发分支 {0} 的工作区与基线 {1} 对比",
        "projects.missingRepo" to "此 IDE 项目中未打开仓库 {0}。",
        "projects.checkoutHint" to "在 Git 中检出 {0} 后，即可查看此项目的改动。",
        "projects.delete" to "删除项目…",
        "projects.deleteTitle" to "删除 Review 项目",
        "projects.deleteButton" to "删除项目",
        "projects.deleteConfirm" to "删除「{0}」及其在所有基线下的本地 Review 记录？此操作无法撤销。\n\n开发分支：{1}\n仓库：{2}",
        "projects.locked" to "开发分支 {0} 已绑定基线 {1}。",
        "projects.boundBaseline" to "EzCR：项目已绑定基线 {0}",
        "projects.unbound" to "开发分支 {0} 尚未绑定项目。点击「选择项目」可创建。",
        "projects.detachedHint" to "当前检出的是提交。切回本地开发分支后可继续 Review。",
        "projects.default" to "默认项目",
        "projects.rename" to "重命名项目…",
        "projects.count" to "{0} 个 Review 项目",
        "projects.namePrompt" to "为开发分支 {0} 输入项目名称。基线为 {1}。",
        "projects.duplicate" to "此仓库已有同名项目",
        "projects.changed" to "开发分支或项目已变更，请重新选择项目。",
        "projects.detached" to "请先检出本地开发分支",
        "projects.chooseRepo" to "请选择要操作的 Git 仓库",
        "projects.notSaved" to "基线变更尚未保存。",
        "projects.unresolved" to "基线无法解析 · {0}",
        "baseline.commit" to "提交 {0}",
        "baseline.branch" to "跟随分支",
        "baseline.fixedCommit" to "固定提交",
        "git.pinCommit" to "指定提交…",
        "git.commitPrompt" to "输入当前仓库的提交 SHA，可使用唯一的短 SHA。",
        "git.resolveCommit" to "正在查找提交",
        "git.invalidCommit" to "无法在当前仓库中找到唯一匹配的提交，请检查 SHA。",
        "git.setCommitBaseline" to "EzCR: 将基线固定到{0}",
        "git.setCommitBaseline.description" to "始终将工作区与所选提交对比",
        "git.setBranchBaseline.text" to "EzCR: 以所选分支创建 Review 基线",
        "git.setBranchBaseline.desc" to "将所选 Git 分支设为当前 Review 基线",
        "git.setBranchBaseline" to "EzCR: 以分支 ''{0}'' 创建 Review 基线",
        "git.setBranchBaseline.description" to "跟随分支 ''{0}'' 的最新提交",
        "git.activeBaseline" to "✓ EzCR: 当前基线为 ''{0}''",
        "diff.title" to "EzCR 差异：{0}（{1}）",
        "diff.local" to "本地（{0}）",
        "diff.deletedLocally" to "本地已删除",

        // Line & File States
        "state.baseline" to "基线代码 (无改动)",
        "state.unreviewed" to "改动 · 未 Review",
        "state.reviewed" to "改动 · 已 Review",
        "state.deleted.unreviewed" to "删除代码 · 未 Review",
        "state.deleted.reviewed" to "删除代码 · 已 Review",

        "change.added" to "新增",
        "change.modified" to "修改",
        "change.deleted" to "删除",
        "change.renamed" to "重命名",

        // Editor & Context Menu Actions
        "action.group.title" to "EzCR 代码 Review",
        "action.markReviewed.text" to "EzCR: 标记为已 Review",
        "action.markReviewed.desc" to "将当前行或选中的改动行标记为已确认无误 (Reviewed)",
        "action.releaseReview.text" to "EzCR: 释放 Review (恢复未审)",
        "action.releaseReview.desc" to "取消当前行或选中行的已 Review 标记，恢复为待 Review 状态",
        "action.toggleReview.text" to "EzCR: 切换选中行 Review 状态",
        "action.toggleReview.desc" to "切换当前行或选中改动行的已 Review / 未 Review 状态",
        "action.nextUnreviewed.text" to "EzCR: 跳转到下一处未 Review 改动",
        "action.nextUnreviewed.desc" to "跳转到当前文件或下一个文件中的未 Review 代码改动",
        "action.prevUnreviewed.text" to "EzCR: 跳转到上一处未 Review 改动",
        "action.prevUnreviewed.desc" to "跳转到上一处未 Review 的代码改动",
        "action.markFileReviewed.text" to "EzCR: 标记当前文件全部已 Review",
        "action.markFileReviewed.desc" to "将当前文件的所有改动行一次性标记为已 Review",
        "action.releaseFileReview.text" to "EzCR: 释放当前文件全部 Review",
        "action.releaseFileReview.desc" to "清空当前文件的所有已 Review 标记",
        "action.compareWithBase.text" to "EzCR: 与当前 Review 基线对比 Diff",
        "action.compareWithBase.desc" to "打开并排 Diff 视图对比当前 Review 基线与本地代码",
        "action.toggleHighlight.text" to "EzCR: 开启/关闭编辑器 Review 高亮",
        "action.toggleHighlight.desc" to "临时切换编辑器内的 EzCR 改动高亮显示（不丢失任何已保存进度）",

        // Gutter Hunk Popup
        "popup.hunk.title" to "对比基线 {0} · {1}",
        "popup.hunk.baseRange" to "基线 {0}",
        "popup.hunk.currentRange" to "工作区 {0}",
        "popup.hunk.previewLimited" to "仅预览部分基线代码，打开完整 Diff 可查看全部内容。",
        "popup.hunk.stats" to "当前改动块已确认 {0} / {1}",
        "popup.hunk.deletedInfo" to "相对于基线 {0} 删除了 {1} 行代码",
        "popup.hunk.addedInfo" to "相对于基线 {0} 新增了 {1} 行代码（基线无原内容）",
        "popup.hunk.baseHeader" to "基线原代码 ({0}):",
        "popup.hunk.markBtn" to "✓ 标记此块已 Review",
        "popup.hunk.releaseBtn" to "↺ 释放此块 Review",
        "popup.hunk.diffBtn" to "⇄ 打开完整 Diff",

        // Tool Window
        "tw.refresh" to "刷新基线对比列表",
        "tw.locateCurrentFile" to "定位当前文件",
        "tw.locateCurrentFile.desc" to "在 EzCR 中选中编辑器当前打开的改动文件",
        "tw.editorMarks.show" to "显示编辑器 Review 标记",
        "tw.editorMarks.hide" to "隐藏编辑器 Review 标记",
        "tw.refresh.scanning" to "正在查找相对 {0} 的变更",
        "tw.refresh.comparing" to "正在与 {0} 对比",
        "tw.refresh.files" to "正在对比文件 {0} / {1}",
        "tw.filterUnreviewed" to "仅显示未完成 Review 的文件",
        "tw.viewMode.list" to "列表视图",
        "tw.viewMode.list.desc" to "以平铺列表展示改动文件",
        "tw.viewMode.tree" to "目录树视图",
        "tw.viewMode.tree.desc" to "以目录 + 文件树形结构展示改动文件",
        "tw.tree.expandAll" to "展开全部目录",
        "tw.tree.collapseAll" to "折叠全部目录",
        "tw.tree.fileCount" to "{0} 个文件",
        "tw.tree.pendingBadge" to "{0}/{1}",
        "tw.nextUnreviewed" to "下一处未 Review 改动",
        "tw.markSelectedFiles" to "标记选中文件已 Review",
        "tw.releaseSelectedFiles" to "释放选中文件 Review",
        "tw.clearAll" to "清空当前基线全部 Review 记录",
        "tw.clearAll.confirm.title" to "确认清空全部 Review 标记",
        "tw.clearAll.confirm.msg" to "确定要清空针对基线 {0} 的全部已 Review 进度吗？",
        "tw.openSettings" to "EzCR 设置与快捷键",
        "tw.openDiff" to "打开与基线 Diff 对比",
        "tw.jumpFirstUnreviewed" to "打开并定位到未 Review 改动",
        "tw.summary.noRepo" to "当前项目未检测到 Git 仓库",
        "tw.summary.noBaseline" to "尚未创建 Review 基线 · 请在 Git 历史 (Git Log) 右键分支或提交创建基线，或点击上方按钮选择",
        "tw.summary.clean" to "相对于基线 {0} 暂无任何代码改动",
        "tw.summary.progress" to "已审 {0}/{1} 行 · {2}/{3} 个文件",
        "tw.empty.noBaseline" to "点击「选择项目」创建 Review 项目，或在 Git 历史中右键分支或提交选择基线",
        "tw.empty.clean" to "当前工作区与基线 {0} 一致，没有改动文件",
        "tw.empty.allReviewedFiltered" to "所有改动文件均已完成 Review！(取消过滤可查看全部文件)",
        "tw.file.deletedBadge" to "文件已删除",
        "tw.file.reviewedBadge" to "✓ {0}/{1}",
        "tw.file.pendingBadge" to "{0}/{1} 已审",

        // Status Bar & Project View
        "status.noGit" to "EzCR: 无 Git",
        "status.noBaseline" to "EzCR: 未设基线",
        "status.refresh.scanning" to "EzCR: 正在查找变更",
        "status.refresh.comparing" to "EzCR: 正在对比 {0}/{1}",
        "status.clean" to "EzCR: {0} (无改动)",
        "status.allReviewed" to "EzCR: {0} ✓ 全部已审 ({1})",
        "status.pending" to "EzCR: {0} · 待审 {1} 行",
        "status.tooltip.noBaseline" to "尚未创建 EzCR Review 基线\n可在 Git 历史 (Git Log) 右键分支或提交创建基线，或点击此处选择基线",
        "status.tooltip" to "当前 Review 基线: {0}\nReview 进度: {1} / {2} 行改动已确认\n点击管理项目或打开面板",
        "projectView.reviewed" to "✓ 已Review",
        "projectView.unreviewed" to "待Review:{0}",

        // Notifications / Hints
        "notify.allReviewed" to "所有相对于基线 {0} 的改动均已完成 Review！",
        "notify.noBaselineYet" to "请先在 Git 历史 (Git Log) 中右键选择分支或提交创建 Review 基线",
        "notify.refreshFailed" to "EzCR 对比刷新失败。详情见 IDEA 日志。",
        "notify.baselineCreated" to "已创建 EzCR Review 基线: {0}",

        // Settings UI
        "settings.displayName" to "EzCR Code Review",
        "settings.section.git" to "当前项目的 Review 基线",
        "settings.baseline" to "项目基线",
        "settings.baseline.hint" to "选分支时，基线自动跟随最新提交。选固定提交时，可输入完整或唯一的短 SHA。",
        "settings.section.comparison" to "对比偏好（所有项目）",
        "settings.includeUntracked" to "在基线对比中包含未跟踪文件",
        "settings.ignoreWhitespace" to "忽略行首尾空白字符差异 (Ignore Trimming Whitespace)",
        "settings.section.ui" to "界面与编辑器高亮设置",
        "settings.language" to "插件界面语言:",
        "settings.enableHighlight" to "启用编辑器代码行 Review 状态高亮",
        "settings.showLineBg" to "显示整行背景色区分 (未 Review / 已 Review)",
        "settings.showGutter" to "显示行号左侧色条标记 (支持点击查看基线原代码)",
        "settings.showStripe" to "在右侧滚动条显示未 Review 标记刻度",
        "settings.decorateTree" to "在项目文件树 (Project View) 显示文件 Review 进度标记",
        "settings.section.colors" to "颜色自定义 (自动适配浅色/深色主题)",
        "settings.color.unreviewedBg" to "改动但未 Review · 行背景色:",
        "settings.color.unreviewedGutter" to "改动但未 Review · 左侧边栏/滚动条色:",
        "settings.color.reviewedBg" to "改动且已 Review · 行背景色:",
        "settings.color.reviewedGutter" to "改动且已 Review · 左侧边栏色:",
        "settings.resetColors" to "恢复默认主题配色",
        "settings.keymapBtn" to "配置快捷键 (打开 IDEA Keymap -> EzCR)...",
        "settings.isolationNote" to "对比、界面与配色偏好在所有项目间共用。项目名称、分支绑定和已审进度保存在当前项目的 .idea/ezcr.xml。"
    )

    private val EN_MESSAGES: Map<String, String> = mapOf(
        // General
        "plugin.name" to "EzCR Code Review",
        "toolwindow.title" to "EzCR Review",

        // Comparison Mode & Language
        "lang.zh" to "简体中文",
        "lang.en" to "English",
        "lang.auto" to "Follow IDE Language",

        // Git History & Baseline Creation Actions
        "projects.title" to "Manage Review Projects",
        "projects.select" to "Select Project",
        "projects.all" to "All Active Projects",
        "projects.create" to "Create Project for {0}",
        "projects.pairHint" to "Compare the working tree of {0} with baseline {1}",
        "projects.missingRepo" to "Repository {0} is not open in this IDE project.",
        "projects.checkoutHint" to "Check out {0} in Git to see changes for this project.",
        "projects.delete" to "Delete Project…",
        "projects.deleteTitle" to "Delete Review Project",
        "projects.deleteButton" to "Delete Project",
        "projects.deleteConfirm" to "Delete {0} and its local review history for every baseline? This cannot be undone.\n\nDevelopment branch: {1}\nRepository: {2}",
        "projects.locked" to "Development branch {0} is bound to {1}.",
        "projects.boundBaseline" to "EzCR: Project is bound to {0}",
        "projects.unbound" to "Development branch {0} has no project yet. Click Select Project to create one.",
        "projects.detachedHint" to "A commit is checked out. Switch to a local development branch to continue reviewing.",
        "projects.default" to "Default Project",
        "projects.rename" to "Rename Project…",
        "projects.count" to "{0} review projects",
        "projects.namePrompt" to "Name the project for development branch {0}. Its baseline is {1}.",
        "projects.duplicate" to "A project in this repository already uses this name",
        "projects.changed" to "The development branch or project changed. Select the project again.",
        "projects.detached" to "Check out a local development branch first",
        "projects.chooseRepo" to "Choose a Git repository",
        "projects.notSaved" to "The baseline change has not been saved.",
        "projects.unresolved" to "Unresolved baseline · {0}",
        "baseline.commit" to "commit {0}",
        "baseline.branch" to "Follow branch",
        "baseline.fixedCommit" to "Fixed commit",
        "git.pinCommit" to "Specify Commit…",
        "git.commitPrompt" to "Enter a commit SHA from this repository. A unique abbreviation is sufficient.",
        "git.resolveCommit" to "Looking up commit",
        "git.invalidCommit" to "The SHA must identify a single commit in this repository.",
        "git.setCommitBaseline" to "EzCR: Pin Review Baseline to {0}",
        "git.setCommitBaseline.description" to "Always compare the working tree with the selected commit",
        "git.setBranchBaseline.text" to "EzCR: Create Review Baseline from Selected Branch",
        "git.setBranchBaseline.desc" to "Set the selected Git branch as the active review baseline",
        "git.setBranchBaseline" to "EzCR: Create Review Baseline from Branch ''{0}''",
        "git.setBranchBaseline.description" to "Follow the latest commit on branch ''{0}''",
        "git.activeBaseline" to "✓ EzCR: Active Baseline ''{0}''",
        "diff.title" to "EzCR diff: {0} ({1})",
        "diff.local" to "Local ({0})",
        "diff.deletedLocally" to "Deleted locally",

        // Line & File States
        "state.baseline" to "Baseline Code (Unchanged)",
        "state.unreviewed" to "Changed · Unreviewed",
        "state.reviewed" to "Changed · Reviewed",
        "state.deleted.unreviewed" to "Deleted Lines · Unreviewed",
        "state.deleted.reviewed" to "Deleted Lines · Reviewed",

        "change.added" to "Added",
        "change.modified" to "Modified",
        "change.deleted" to "Deleted",
        "change.renamed" to "Renamed",

        // Editor & Context Menu Actions
        "action.group.title" to "EzCR Code Review",
        "action.markReviewed.text" to "EzCR: Mark Lines as Reviewed",
        "action.markReviewed.desc" to "Mark changed lines in the current line or selection as Reviewed",
        "action.releaseReview.text" to "EzCR: Release Review on Lines",
        "action.releaseReview.desc" to "Clear Reviewed status on the current line or selection back to Unreviewed",
        "action.toggleReview.text" to "EzCR: Toggle Review on Selected Lines",
        "action.toggleReview.desc" to "Toggle Reviewed / Unreviewed status on changed lines in selection",
        "action.nextUnreviewed.text" to "EzCR: Next Unreviewed Change",
        "action.nextUnreviewed.desc" to "Jump to the next unreviewed change in the current or next file",
        "action.prevUnreviewed.text" to "EzCR: Previous Unreviewed Change",
        "action.prevUnreviewed.desc" to "Jump to the previous unreviewed change",
        "action.markFileReviewed.text" to "EzCR: Mark Entire File as Reviewed",
        "action.markFileReviewed.desc" to "Mark all changed lines in the current file as Reviewed",
        "action.releaseFileReview.text" to "EzCR: Release Review on Entire File",
        "action.releaseFileReview.desc" to "Reset all Reviewed marks in the current file",
        "action.compareWithBase.text" to "EzCR: Compare File with Active Baseline",
        "action.compareWithBase.desc" to "Open side-by-side Diff view against the active Review Baseline",
        "action.toggleHighlight.text" to "EzCR: Toggle Editor Review Highlighting",
        "action.toggleHighlight.desc" to "Temporarily show or hide EzCR editor line highlights without losing state",

        // Gutter Hunk Popup
        "popup.hunk.title" to "Baseline {0} · {1}",
        "popup.hunk.baseRange" to "Baseline lines {0}",
        "popup.hunk.currentRange" to "Working tree lines {0}",
        "popup.hunk.previewLimited" to "Showing part of the baseline code. Open the full diff to see all changes.",
        "popup.hunk.stats" to "Reviewed {0} / {1} in this hunk",
        "popup.hunk.deletedInfo" to "{1} line(s) deleted compared to baseline {0}",
        "popup.hunk.addedInfo" to "{1} line(s) added compared to baseline {0} (absent in baseline)",
        "popup.hunk.baseHeader" to "Baseline code ({0}):",
        "popup.hunk.markBtn" to "✓ Mark Hunk Reviewed",
        "popup.hunk.releaseBtn" to "↺ Release Hunk Review",
        "popup.hunk.diffBtn" to "⇄ Open Full Diff",

        // Tool Window
        "tw.refresh" to "Refresh Changed Files",
        "tw.locateCurrentFile" to "Locate Current File",
        "tw.locateCurrentFile.desc" to "Select the changed file open in the editor in EzCR",
        "tw.editorMarks.show" to "Show Editor Review Marks",
        "tw.editorMarks.hide" to "Hide Editor Review Marks",
        "tw.refresh.scanning" to "Finding changes against {0}",
        "tw.refresh.comparing" to "Comparing against {0}",
        "tw.refresh.files" to "Comparing files {0} / {1}",
        "tw.filterUnreviewed" to "Show Only Unreviewed Files",
        "tw.viewMode.list" to "List View",
        "tw.viewMode.list.desc" to "Show changed files as a flat list",
        "tw.viewMode.tree" to "Tree View",
        "tw.viewMode.tree.desc" to "Show changed files grouped by directory tree",
        "tw.tree.expandAll" to "Expand All Directories",
        "tw.tree.collapseAll" to "Collapse All Directories",
        "tw.tree.fileCount" to "{0,choice,0#0 files|1#1 file|1<{0} files}",
        "tw.tree.pendingBadge" to "{0}/{1}",
        "tw.nextUnreviewed" to "Jump to Next Unreviewed Change",
        "tw.markSelectedFiles" to "Mark Selected File(s) Reviewed",
        "tw.releaseSelectedFiles" to "Release Selected File(s) Review",
        "tw.clearAll" to "Clear All Review Marks for Baseline",
        "tw.clearAll.confirm.title" to "Clear All Review Marks",
        "tw.clearAll.confirm.msg" to "Clear all Reviewed marks against baseline {0}?",
        "tw.openSettings" to "EzCR Settings & Shortcuts",
        "tw.openDiff" to "Compare with Baseline",
        "tw.jumpFirstUnreviewed" to "Open & Jump to Unreviewed Change",
        "tw.summary.noRepo" to "No Git repository detected in project",
        "tw.summary.noBaseline" to "No Review Baseline set · Right-click a branch or commit in Git Log to create baseline, or choose above",
        "tw.summary.clean" to "No changes compared to baseline {0}",
        "tw.summary.progress" to "Reviewed {0}/{1} lines · {2}/{3} files",
        "tw.empty.noBaseline" to "Choose a baseline above or right-click a branch or commit in Git History to create a Review Baseline",
        "tw.empty.clean" to "Workspace matches baseline {0} with no changed files",
        "tw.empty.allReviewedFiltered" to "All changed files are Reviewed! (Disable filter to view all files)",
        "tw.file.deletedBadge" to "Deleted",
        "tw.file.reviewedBadge" to "✓ {0}/{1}",
        "tw.file.pendingBadge" to "{0}/{1} rev",

        // Status Bar & Project View
        "status.noGit" to "EzCR: No Git",
        "status.noBaseline" to "EzCR: No Baseline",
        "status.refresh.scanning" to "EzCR: Finding changes",
        "status.refresh.comparing" to "EzCR: Comparing {0}/{1}",
        "status.clean" to "EzCR: {0} (Clean)",
        "status.allReviewed" to "EzCR: {0} ✓ All Reviewed ({1})",
        "status.pending" to "EzCR: {0} · {1} unreviewed",
        "status.tooltip.noBaseline" to "No EzCR Review Baseline created yet.\nRight-click a branch or commit in Git Log or click here to choose a baseline.",
        "status.tooltip" to "Active Baseline: {0}\nProgress: {1} / {2} changed lines reviewed\nClick to manage projects or open the EzCR panel",
        "projectView.reviewed" to "✓ Reviewed",
        "projectView.unreviewed" to "Unreviewed:{0}",

        // Notifications / Hints
        "notify.allReviewed" to "All changes compared to baseline {0} have been reviewed!",
        "notify.noBaselineYet" to "Please right-click a branch or commit in Git History (Git Log) to create a Review Baseline first.",
        "notify.refreshFailed" to "EzCR could not refresh the comparison. See the IDEA log for details.",
        "notify.baselineCreated" to "EzCR Review Baseline created: {0}",

        // Settings UI
        "settings.displayName" to "EzCR Code Review",
        "settings.section.git" to "Review baseline for this project",
        "settings.baseline" to "Project baseline",
        "settings.baseline.hint" to "Follow a branch as it changes, or pin a commit by its full or uniquely abbreviated SHA.",
        "settings.section.comparison" to "Comparison preferences for all projects",
        "settings.includeUntracked" to "Include untracked files in baseline comparison",
        "settings.ignoreWhitespace" to "Ignore leading/trailing whitespace differences",
        "settings.section.ui" to "Editor Highlighting & UI",
        "settings.language" to "Plugin UI Language:",
        "settings.enableHighlight" to "Enable editor line review highlighting",
        "settings.showLineBg" to "Show full-line background tint (Unreviewed / Reviewed)",
        "settings.showGutter" to "Show left gutter status bar (click to preview base code)",
        "settings.showStripe" to "Show unreviewed marks on editor right scrollbar",
        "settings.decorateTree" to "Show review status badges in Project View file tree",
        "settings.section.colors" to "Custom Colors (Theme-aware Light / Dark)",
        "settings.color.unreviewedBg" to "Changed & Unreviewed · Line Background:",
        "settings.color.unreviewedGutter" to "Changed & Unreviewed · Gutter / Stripe:",
        "settings.color.reviewedBg" to "Changed & Reviewed · Line Background:",
        "settings.color.reviewedGutter" to "Changed & Reviewed · Gutter Marker:",
        "settings.resetColors" to "Restore Default Theme Colors",
        "settings.keymapBtn" to "Configure Shortcuts (Open Keymap -> EzCR)...",
        "settings.isolationNote" to "Comparison, display and color preferences apply to all projects. Review project names, branch bindings and progress are saved in the current project’s .idea/ezcr.xml."
    )
}
