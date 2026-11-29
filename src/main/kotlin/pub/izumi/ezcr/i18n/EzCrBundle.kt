package pub.izumi.ezcr.i18n

import pub.izumi.ezcr.model.UiLanguage
import java.text.MessageFormat
import java.util.Locale

/**
 * Lightweight bilingual localization bundle for EzCR.
 * Defaults to Simplified Chinese so Chinese UI labels work out-of-the-box even when
 * the host OS / IDE runs under an en_US locale, while allowing instant switching in Settings.
 */
object EzCrBundle {

    @Volatile
    var configuredLanguage: UiLanguage = UiLanguage.ZH_CN

    fun isChinese(): Boolean = when (configuredLanguage) {
        UiLanguage.ZH_CN -> true
        UiLanguage.EN -> false
        UiLanguage.AUTO -> Locale.getDefault().language.lowercase(Locale.ROOT).startsWith("zh")
    }

    fun msg(key: String, vararg params: Any): String {
        val table = if (isChinese()) ZH_MESSAGES else EN_MESSAGES
        val pattern = table[key] ?: EN_MESSAGES[key] ?: key
        return if (params.isEmpty()) pattern else MessageFormat.format(pattern, *params)
    }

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

        // Git History & Branch Baseline Creation Actions
        "projects.title" to "管理 Review 项目",
        "projects.locked" to "开发分支 {0} 已绑定基线 {1}。如需更改，请打开「已保存的项目」。",
        "projects.boundBaseline" to "EzCR：项目已绑定基线 {0}",
        "projects.changeMenu" to "更改基线…",
        "projects.changeTitle" to "更改项目基线",
        "projects.changeButton" to "更改基线",
        "projects.changeConfirm" to "项目：{0}\n开发分支：{1}\n原基线：{2}\n新基线：{3}\n\n旧基线的已审标记会保留。新基线使用它自己的进度，首次使用时从未审开始。换回原基线可继续原来的 Review。",
        "projects.saved" to "已保存的项目",
        "projects.unbound" to "开发分支 {0} 尚未绑定项目，选择基线即可创建。",
        "projects.closed" to "「{0}」的基线已关闭。可在「已保存的项目」中恢复。",
        "projects.detachedHint" to "当前检出的是提交。切回本地开发分支后可继续 Review。",
        "projects.default" to "默认项目",
        "projects.rename" to "重命名项目…",
        "projects.resume" to "恢复此基线",
        "projects.paused" to "{0}（已关闭）",
        "projects.count" to "{0} 个 Review 项目",
        "projects.namePrompt" to "为开发分支 {0} 输入项目名称。基线分支为 {1}。",
        "projects.duplicate" to "此仓库已有同名项目",
        "projects.changed" to "开发分支或项目已变更，请重新选择基线。",
        "projects.detached" to "请先检出本地开发分支",
        "projects.chooseRepo" to "请选择要操作的 Git 仓库",
        "projects.notSaved" to "基线变更尚未保存。",
        "projects.unresolved" to "基线无法解析 · {0}",
        "git.setBranchBaseline" to "EzCR: 以分支 ''{0}'' 创建 Review 基线",
        "git.setBranchBaseline.description" to "以分支 ''{0}'' 创建 Review 基线",
        "git.setBranchBaseline.active" to "✓ EzCR: 当前基线为 ''{0}''",
        "git.clearBaseline" to "EzCR: 关闭当前 Review 基线 ({0})",
        "git.clearBaseline.short" to "关闭当前基线",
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
        "popup.hunk.title" to "对比基线 {0} ({1}) · {2}",
        "popup.hunk.stats" to "当前改动块已确认 {0} / {1}",
        "popup.hunk.deletedInfo" to "相对于基线 {0} 删除了 {1} 行代码",
        "popup.hunk.addedInfo" to "相对于基线 {0} 新增了 {1} 行代码（基线无原内容）",
        "popup.hunk.baseHeader" to "基线原代码 ({0}):",
        "popup.hunk.markBtn" to "✓ 标记此块已 Review",
        "popup.hunk.releaseBtn" to "↺ 释放此块 Review",
        "popup.hunk.diffBtn" to "⇄ 打开完整 Diff",

        // Tool Window
        "tw.targetLabel" to "当前基线:",
        "tw.selectBranchBtn" to "选择分支创建基线 ▾",
        "tw.switchBranch" to "管理 Review 项目与基线",
        "tw.fetchRemote" to "Git Fetch 更新远端分支",
        "tw.fetchRunning" to "正在执行 Git Fetch 更新远端分支...",
        "tw.fetchDone" to "远端分支已更新，Review 基线对比已刷新",
        "tw.refresh" to "刷新基线对比列表",
        "tw.refresh.scanning" to "正在查找相对 {0} 的变更",
        "tw.refresh.comparing" to "正在与 {0} 对比",
        "tw.refresh.files" to "{0} / {1} 个文件",
        "tw.filterUnreviewed" to "仅显示未完成 Review 的文件",
        "tw.viewMode.list" to "列表视图",
        "tw.viewMode.list.desc" to "以平铺列表展示改动文件",
        "tw.viewMode.tree" to "目录树视图",
        "tw.viewMode.tree.desc" to "以目录 + 文件树形结构展示改动文件",
        "tw.tree.expandAll" to "展开全部目录",
        "tw.tree.collapseAll" to "折叠全部目录",
        "tw.tree.fileCount" to "{0} 个文件",
        "tw.nextUnreviewed" to "下一处未 Review 改动",
        "tw.markSelectedFiles" to "标记选中文件已 Review",
        "tw.releaseSelectedFiles" to "释放选中文件 Review",
        "tw.clearAll" to "清空当前基线全部 Review 记录",
        "tw.clearAll.confirm.title" to "确认清空全部 Review 标记",
        "tw.clearAll.confirm.msg" to "确定要清空针对基线 {0} 的全部已 Review 进度吗？\n（本地 Git 代码与提交状态不会受到任何影响）",
        "tw.openSettings" to "EzCR 设置与快捷键",
        "tw.openDiff" to "打开与基线 Diff 对比",
        "tw.jumpFirstUnreviewed" to "打开并定位到未 Review 改动",
        "tw.summary.noRepo" to "当前项目未检测到 Git 仓库",
        "tw.summary.noBaseline" to "尚未创建 Review 基线 · 请在 Git 历史 (Git Log) 右键任意分支创建基线，或点击上方按钮选择",
        "tw.summary.invalidBaseline" to "基线 ''{0}'' 在当前仓库中无法解析，请重新选择基线分支",
        "tw.summary.clean" to "相对于基线 {0} 暂无任何代码改动",
        "tw.summary.progress" to "已 Review {0} / {1} 行改动 ({2}%)  ·  已完成 {3} / {4} 个改动文件",
        "tw.summary.allDone" to "🎉 全部 Review 完成！共确认 {0} 行改动（{1} 个文件）",
        "tw.empty.noBaseline" to "点击左上方按钮选择基线分支，或在 Git 历史中右键分支创建 Review 基线",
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
        "status.off" to "EzCR: 已隐藏高亮 ({0})",
        "status.clean" to "EzCR: {0} (无改动)",
        "status.allReviewed" to "EzCR: {0} ✓ 全部已审 ({1})",
        "status.pending" to "EzCR: {0} · 待审 {1} 行",
        "status.tooltip.noBaseline" to "尚未创建 EzCR Review 基线\n可在 Git 历史 (Git Log) 右键任意分支创建基线，或点击此处选择分支",
        "status.tooltip" to "当前 Review 基线: {0}\nReview 进度: {1} / {2} 行改动已确认\n点击管理项目、关闭基线或打开面板",
        "projectView.reviewed" to "✓ 已Review",
        "projectView.unreviewed" to "待Review:{0}",

        // Notifications / Hints
        "notify.allReviewed" to "所有相对于基线 {0} 的改动均已完成 Review！",
        "notify.noBaselineYet" to "请先在 Git 历史 (Git Log) 中右键选择一个分支创建 Review 基线",
        "notify.refreshFailed" to "EzCR 对比刷新失败。详情见 IDEA 日志。",
        "notify.baselineCreated" to "已创建 EzCR Review 基线: {0}",
        "notify.baselineCleared" to "已关闭当前 EzCR Review 基线（历史已审进度已保留）",

        // Settings UI
        "settings.displayName" to "EzCR Code Review",
        "settings.section.git" to "Review 基线与对比策略",
        "settings.targetBranch" to "项目基线分支",
        "settings.targetBranch.hint" to "创建项目时选择基线。已有项目请在「管理 Review 项目」中更改基线或关闭对比。",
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
        "settings.isolationNote" to "安全说明：所有基线与 Review 状态均独立保存在本地 IDE 工作区数据中，绝不修改任何 Git 索引、提交、分支或工作区文件。"
    )

    private val EN_MESSAGES: Map<String, String> = mapOf(
        // General
        "plugin.name" to "EzCR Code Review",
        "toolwindow.title" to "EzCR Review",

        // Comparison Mode & Language
        "lang.zh" to "简体中文",
        "lang.en" to "English",
        "lang.auto" to "Follow IDE Locale",

        // Git History & Branch Baseline Creation Actions
        "projects.title" to "Manage Review Projects",
        "projects.locked" to "Development branch {0} is bound to {1}. To change its baseline, open Saved Projects.",
        "projects.boundBaseline" to "EzCR: Project is bound to {0}",
        "projects.changeMenu" to "Change Baseline…",
        "projects.changeTitle" to "Change Project Baseline",
        "projects.changeButton" to "Change Baseline",
        "projects.changeConfirm" to "Project: {0}\nDevelopment branch: {1}\nCurrent baseline: {2}\nNew baseline: {3}\n\nReview marks for the current baseline are kept. The new baseline uses its own progress and starts unreviewed on first use. Switching back restores the original progress.",
        "projects.saved" to "Saved Projects",
        "projects.unbound" to "Choose a baseline to create a project for development branch {0}.",
        "projects.closed" to "The baseline for {0} is closed. Resume it under Saved Projects.",
        "projects.detachedHint" to "A commit is checked out. Switch to a local development branch to continue reviewing.",
        "projects.default" to "Default Project",
        "projects.rename" to "Rename Project…",
        "projects.resume" to "Resume This Baseline",
        "projects.paused" to "{0} (closed)",
        "projects.count" to "{0} review projects",
        "projects.namePrompt" to "Name the project for development branch {0}. Its baseline is {1}.",
        "projects.duplicate" to "A project in this repository already uses this name",
        "projects.changed" to "The development branch or project changed. Select the baseline again.",
        "projects.detached" to "Check out a local development branch first",
        "projects.chooseRepo" to "Choose a Git repository",
        "projects.notSaved" to "The baseline change has not been saved.",
        "projects.unresolved" to "Unresolved baseline · {0}",
        "git.setBranchBaseline" to "EzCR: Create Review Baseline from Branch ''{0}''",
        "git.setBranchBaseline.description" to "Create a review baseline from branch ''{0}''",
        "git.setBranchBaseline.active" to "✓ EzCR: Active Baseline ''{0}''",
        "git.clearBaseline" to "EzCR: Close Current Review Baseline ({0})",
        "git.clearBaseline.short" to "Close Active Baseline",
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
        "popup.hunk.title" to "Baseline {0} ({1}) · {2}",
        "popup.hunk.stats" to "Reviewed {0} / {1} in this hunk",
        "popup.hunk.deletedInfo" to "{1} line(s) deleted compared to baseline {0}",
        "popup.hunk.addedInfo" to "{1} line(s) added compared to baseline {0} (absent in baseline)",
        "popup.hunk.baseHeader" to "Baseline code ({0}):",
        "popup.hunk.markBtn" to "✓ Mark Hunk Reviewed",
        "popup.hunk.releaseBtn" to "↺ Release Hunk Review",
        "popup.hunk.diffBtn" to "⇄ Open Full Diff",

        // Tool Window
        "tw.targetLabel" to "Baseline:",
        "tw.selectBranchBtn" to "Select Branch Baseline ▾",
        "tw.switchBranch" to "Manage Review Projects and Baselines",
        "tw.fetchRemote" to "Git Fetch Remote Branches",
        "tw.fetchRunning" to "Running Git Fetch...",
        "tw.fetchDone" to "Remote refs updated and review baseline refreshed",
        "tw.refresh" to "Refresh Changed Files",
        "tw.refresh.scanning" to "Finding changes against {0}",
        "tw.refresh.comparing" to "Comparing against {0}",
        "tw.refresh.files" to "{0} / {1} files",
        "tw.filterUnreviewed" to "Show Only Unreviewed Files",
        "tw.viewMode.list" to "List View",
        "tw.viewMode.list.desc" to "Show changed files as a flat list",
        "tw.viewMode.tree" to "Tree View",
        "tw.viewMode.tree.desc" to "Show changed files grouped by directory tree",
        "tw.tree.expandAll" to "Expand All Directories",
        "tw.tree.collapseAll" to "Collapse All Directories",
        "tw.tree.fileCount" to "{0,choice,0#0 files|1#1 file|1<{0} files}",
        "tw.nextUnreviewed" to "Jump to Next Unreviewed Change",
        "tw.markSelectedFiles" to "Mark Selected File(s) Reviewed",
        "tw.releaseSelectedFiles" to "Release Selected File(s) Review",
        "tw.clearAll" to "Clear All Review Marks for Baseline",
        "tw.clearAll.confirm.title" to "Clear All Review Marks",
        "tw.clearAll.confirm.msg" to "Clear all Reviewed marks against baseline {0}?\n(Local Git status and working tree will not be affected.)",
        "tw.openSettings" to "EzCR Settings & Shortcuts",
        "tw.openDiff" to "Compare with Baseline",
        "tw.jumpFirstUnreviewed" to "Open & Jump to Unreviewed Change",
        "tw.summary.noRepo" to "No Git repository detected in project",
        "tw.summary.noBaseline" to "No Review Baseline set · Right-click a branch in Git Log to create baseline, or choose above",
        "tw.summary.invalidBaseline" to "Baseline ''{0}'' could not be resolved in repository; please pick another branch",
        "tw.summary.clean" to "No changes compared to baseline {0}",
        "tw.summary.progress" to "Reviewed {0} / {1} changed lines ({2}%)  ·  {3} / {4} files complete",
        "tw.summary.allDone" to "🎉 All Reviewed! Confirmed {0} changed lines across {1} files",
        "tw.empty.noBaseline" to "Choose a baseline branch above or right-click a branch in Git History to create a Review Baseline",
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
        "status.off" to "EzCR: Muted ({0})",
        "status.clean" to "EzCR: {0} (Clean)",
        "status.allReviewed" to "EzCR: {0} ✓ All Reviewed ({1})",
        "status.pending" to "EzCR: {0} · {1} unreviewed",
        "status.tooltip.noBaseline" to "No EzCR Review Baseline created yet.\nRight-click any branch in Git Log or click here to choose a baseline branch.",
        "status.tooltip" to "Active Baseline: {0}\nProgress: {1} / {2} changed lines reviewed\nClick to manage projects, close the baseline or open the EzCR panel",
        "projectView.reviewed" to "✓ Reviewed",
        "projectView.unreviewed" to "Unreviewed:{0}",

        // Notifications / Hints
        "notify.allReviewed" to "All changes compared to baseline {0} have been reviewed!",
        "notify.noBaselineYet" to "Please right-click a branch in Git History (Git Log) to create a Review Baseline first.",
        "notify.refreshFailed" to "EzCR could not refresh the comparison. See the IDEA log for details.",
        "notify.baselineCreated" to "EzCR Review Baseline created: {0}",
        "notify.baselineCleared" to "Closed active EzCR Review Baseline (saved progress is preserved)",

        // Settings UI
        "settings.displayName" to "EzCR Code Review",
        "settings.section.git" to "Review Baseline & Comparison Strategy",
        "settings.targetBranch" to "Project baseline branch",
        "settings.targetBranch.hint" to "Choose a baseline when creating a project. For an existing project, use Manage Review Projects to change its baseline or close the comparison.",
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
        "settings.isolationNote" to "Isolation Guarantee: Baseline and Review marks are stored exclusively in IDE workspace state and never touch Git index, commits, or working tree files."
    )
}
