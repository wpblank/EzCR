# AGENTS.md

本文件为 **EzCR (`pub.izumi.ezcr`)** 仓库的项目简介与开发指南，面向开发者与 AI 编程助手。

---

## 1. 项目简介

**EzCR - Easy Code Review** 是一款轻量级、行级（Line-Level）的 JetBrains IDE 代码 Review 插件（支持 IntelliJ IDEA、GoLand、PyCharm、WebStorm 等基于 IntelliJ Platform 2025.1+ 的 IDE）。

### 核心工作流
1. **按需选择基线**：用户在 IDE 的 Git 历史（`Git -> Log` 分支树或提交列表右键）、Git Branches 弹窗、状态栏组件或 `EzCR` 工具窗口中选择本地分支、远程跟踪分支或固定提交作为 Review 基线（新项目默认不激活基线，不硬编码 `master`/`main`）。
2. **对比所选基线与当前工作区**：差异覆盖当前分支已提交改动、暂存区改动、工作区未暂存改动以及编辑器未保存的内存修改；默认仅对比 Git 跟踪文件，可在全局对比偏好中开启包含未跟踪文件。
3. **编辑器三态视觉反馈与交互**：
   - **基线未改动行** (`LineDiffState.BASELINE`)：保持编辑器原始样式，不添加任何 highlighter。
   - **改动 · 未 Review** (`LineDiffState.CHANGED_UNREVIEWED`)：琥珀色整行背景 + 左侧边栏竖条 + 右侧滚动条刻度。
   - **改动 · 已 Review** (`LineDiffState.CHANGED_REVIEWED`)：薄荷绿/森林绿整行背景 + 左侧边栏竖条。
   - **纯删除块** (`HunkKind.DELETED`)：行号左侧三角标记（橙色未审 / 绿色已审），点击弹窗可预览被删基线代码并一键标记或打开完整并排 Diff。
4. **行级 / 块级 / 文件级 / 目录级操作**：支持编辑器单行或多行框选右键与快捷键标记/释放/切换 Review 状态、跨文件跳转下一处/上一处未审改动，以及在 `EzCR` 工具窗口中以平铺列表或目录树视图批量操作。

每个仓库的每个本地开发分支对应一个 Review 项目。项目创建时绑定开发分支和基线。分支基线跟随该引用的最新提交，提交基线保存完整 SHA。工具窗口按项目选择展示范围，检出分支决定可读取的工作区。删除项目会清除该仓库、该开发分支的本地 Review 及流量覆盖记录。流量覆盖由项目本地工作区独立持久化，不能与已审状态混写。

### 核心诉求：把人工 Review 和接口联调覆盖分开

EzCR 面向「先跑应用验证、再集中 Review」的工作流：对比选定的 Git 基线，只关注本次改动；联调时看哪些改动行已经执行、哪些还要补测，Review 时独立标记哪些改动已读。**跑到不等于看过，看过也不等于跑到。**

- **互斥展示**：工具窗口在「Review」和「流量覆盖」之间切换，一次只展示一套编辑器高亮和状态。切换视图不改变已审进度，也不启停采集。流量覆盖中的绿色表示已执行，琥珀色表示确认未执行；无法验证的行保持原样，不计入「只看未执行」。
- **自动采集，不要求开始/结束记录**：检出的分支有启用采集的 EzCR Review 项目时，IDEA 直接启动的本地 Java Debug 自动挂载 JaCoCo（普通 Debug 和「覆盖 Debug」均可）。不修改业务项目的构建配置或原运行配置；Debug 期间后台持续采样，即使正在看 Review。数据反映 JVM 执行，包含启动、后台任务和接口调用，不代表某个单独请求。
- **历史随项目保存**：在项目本地工作区单独保存覆盖历史（通常是 `.idea/workspace.xml`），按仓库、开发分支、基线、文件路径和源码版本隔离。同一版本执行过就继续保留绿色；不能把旧版本的覆盖套到修改过的源码上。结束 Debug 或关闭 IDEA 不删历史，下次打开/调试可继续查看和累计。
- **清除和删除的边界**：「清除覆盖数据」只清空并暂停所选项目的覆盖，不影响 Review 记录或其他项目；恢复从下一次 Debug 生效。删除 Review 项目则同时删除它的 Review 和覆盖数据。清除或删除前启动的采集不能回填旧数据。
- **当前范围**：仅实现 IDEA 直接启动的本地 Java Debug，JaCoCo 只监听本机回环；非 Java IDE 的 Review 功能不依赖 Java 插件。远程 Debug、托管环境远程采集、WSL、容器和 HotSwap 暂不纳入。

### 核心设计原则（不可违背）
- **只读访问 Git**：
  - 项目与基线绑定、已审记录保存在项目的 `.idea/ezcr.xml`。界面、配色与对比偏好保存在 IDE 配置目录的 `options/ezcr.xml`。两个作用域均由 IntelliJ 持久化组件读写。
  - `EzCrGitService` 只能执行只读 Git 命令（`for-each-ref`、`diff`、`ls-files`、`check-ignore`、`cat-file`），且 `git diff` 必须携带 `-c diff.autoRefreshIndex=false` 以避免刷新 `.git/index`。通过 IDE 自带的 Git 功能更新远端跟踪分支。
- **抗行号偏移与 Rebase 迁移**：
  - 已审行锚点为 `LineAnchorKey(hunkBaseStartLine, contentHash, occurrenceInHunk)`（序列化格式 `L:<baseLine>:<occ>:<sha256_16>`），删除块锚点为 `DeletionAnchorKey(hunkBaseStartLine, deletedContentHash)`（格式 `D:<baseLine>:<sha256_16>`）。
  - 在文件其他位置增删代码不会使已审行失效；修改已审行自身内容会自动重置为未审；当基线分支对应的上游文件 blob 变化时，通过 `LineReviewDiffEngine.migrateKeysOnBaseChange` 尽量迁移未改动的已审记录。
- **严格遵守 `.gitignore` 规则**：全量刷新与单文件刷新均通过 `git check-ignore --no-index` 过滤被忽略路径（即使该路径已在索引或基线中被跟踪）。

---

## 2. 技术栈与构建命令

| 项目 | 配置 |
| :--- | :--- |
| Plugin ID | `pub.izumi.ezcr` |
| 语言与工具链 | Kotlin `2.3.21`（`apiVersion` / `languageVersion` = `2.1`），JVM Toolchain `21`，`kotlin.stdlib.default.dependency = false` |
| 构建工具 | Gradle `9.4.1` Wrapper + IntelliJ Platform Gradle Plugin `2.20.1`（见 `gradle/libs.versions.toml`） |
| 目标平台 | IntelliJ IDEA Community `2025.1`（`sinceBuild = 251`，`untilBuild = null`，兼容 2025.x / 2026.x+） |
| 依赖插件 | `com.intellij.modules.platform`、`Git4Idea` |
| 测试框架 | JUnit 4 (`4.13.2`) + IntelliJ Platform `TestFrameworkType.Platform` (`BasePlatformTestCase`) |

### 常用命令
> Windows PowerShell 下将 `./gradlew` 替换为 `.\gradlew.bat`。

```bash
# 运行全部单元测试与平台集成测试
./gradlew test

# 运行单个测试类
./gradlew test --tests "pub.izumi.ezcr.diff.LineReviewDiffEngineTest"

# 清理、测试并构建插件安装包（产物：build/distributions/ezcr-<version>.zip）
./gradlew clean test buildPlugin

# 启动沙箱 IDE 进行手动联调
./gradlew runIde

# 运行 IntelliJ Plugin Verifier 兼容性校验（请勿提交生成的 verification-* 目录）
./gradlew verifyPlugin
```

> 说明：`gradle.properties` 中关闭了 `org.gradle.configuration-cache = false`，`build.gradle.kts` 中设置了 `buildSearchableOptions = false`。Maven 仓库优先使用华为云镜像，其次 Maven Central 与 IntelliJ Platform 默认仓库。

---

## 3. 代码结构与模块职责

源码位于 `src/main/kotlin/pub/izumi/ezcr/`，资源位于 `src/main/resources/`，测试位于 `src/test/kotlin/pub/izumi/ezcr/`。

```text
src/
├── main/
│   ├── kotlin/pub/izumi/ezcr/
│   │   ├── model/
│   │   │   └── EzCrModels.kt                # 核心领域模型（状态枚举、AnchorKey、DiffHunk、FileReviewSnapshot、ProjectReviewSummary 等）
│   │   ├── diff/
│   │   │   ├── MyersLineDiff.kt             # 纯 Kotlin Myers O((N+M)D) 行级 Diff 算法（含前缀/后缀裁剪、哈希加速与大改动回退）
│   │   │   └── LineReviewDiffEngine.kt      # 逻辑行切分（兼容 CRLF/LF）、SHA-256 短哈希、Hunk/Snapshot 构建及基线变更 Key 迁移
│   │   ├── git/
│   │   │   └── EzCrGitService.kt            # 只读 Git 查询服务、批量 cat-file 预加载 + LRU Blob 缓存、二进制判定与 check-ignore 过滤
│   │   ├── state/
│   │   │   ├── EzCrSettingsService.kt       # 项目名称与分支绑定（.idea/ezcr.xml）
│   │   │   ├── EzCrPreferences.kt           # IDE 全局偏好（options/ezcr.xml），控制语言、高亮、颜色、视图与对比选项
│   │   │   ├── EzCrReviewStateService.kt    # 项目级已审进度持久化（.idea/ezcr.xml），按 repoRoot::localBranch::baselineKey 隔离
│   │   │   └── EzCrTopic.kt                 # 全局偏好与项目变更通知，以及项目级刷新进度通知
│   │   ├── service/
│   │   │   ├── EzCrStartupActivity.kt       # ProjectActivity：项目打开后触发 EzCrProjectService 初始化
│   │   │   └── EzCrProjectService.kt        # 核心协调服务：监听 Git/VFS/Document/配色/设置变更，调度后台刷新与操作并发布到 UI
│   │   ├── actions/
│   │   │   ├── EzCrActions.kt               # 编辑器/项目树/Tools 菜单的标记、释放、切换、导航、Diff 与高亮开关 Action
│   │   │   └── EzCrGitActions.kt            # Git Log 分支树、提交右键菜单与 Git Branches 弹窗的分支和提交基线创建 Action
│   │   ├── i18n/
│   │   │   └── EzCrBundle.kt                # 内置中英文案与 MessageFormat 格式化，默认跟随 IDE 界面语言
│   │   └── ui/
│   │       ├── EzCrColors.kt                # 浅色/深色主题自适应配色与用户自定义 RGB 覆盖
│   │       ├── editor/
│   │       │   ├── EditorSelectionHelper.kt         # 多光标 0-based 行号提取（自动排除列 0 结束的尾随行）
│   │       │   ├── EzCrEditorHighlighterManager.kt  # RangeHighlighter 渲染、左侧可点击 GutterRenderer 与滚动条刻度
│   │       │   └── EzCrHunkPopup.kt                 # 点击边栏色条/删除三角弹出的基线代码预览与快捷操作浮窗
│   │       ├── toolwindow/
│   │       │   ├── EzCrFileTreeModel.kt             # 纯模型层目录树构建器（多仓库根区分、单子目录压缩、聚合进度统计）
│   │       │   └── EzCrToolWindow.kt                # 自适应底部与侧边栏的 EzCR 面板：列表/目录树切换、过滤、文字进度、工具栏与右键菜单
│   │       ├── statusbar/
│   │       │   └── EzCrStatusBarWidget.kt           # 状态栏进度展示与项目管理弹窗
│   │       ├── projectview/
│   │       │   └── EzCrProjectViewNodeDecorator.kt  # Project View 文件节点追加 [✓ 已Review] / [待Review:N] 标记
│   │       └── settings/
│   │           └── EzCrSettingsConfigurable.kt      # Settings -> Tools -> EzCR Code Review 设置页与 Keymap 跳转
│   └── resources/
│       ├── META-INF/plugin.xml              # 扩展点、Action 注册、默认快捷键与菜单挂载配置
│       ├── pluginIcon.svg / pluginIcon_dark.svg
│       └── icons/ezcrToolWindow.svg / ezcrToolWindow_dark.svg
└── test/kotlin/pub/izumi/ezcr/
    ├── diff/MyersLineDiffTest.kt
    ├── diff/LineReviewDiffEngineTest.kt
    ├── state/GitOutputParsingAndStateIsolationTest.kt
    ├── ui/toolwindow/EzCrFileTreeModelTest.kt
    └── integration/EditorSelectionAndPlatformIntegrationTest.kt
```

---

## 4. 核心架构与线程模型

修改服务层或 UI 代码时，需严格遵守 IntelliJ Platform 线程约束与本项目的并发约定：

1. **单线程后台串行化 (`EzCR-Coordinator`)**：
   - `EzCrProjectService` 通过 `AppExecutorUtil.createBoundedApplicationPoolExecutor("EzCR-Coordinator", 1)` 串行执行所有 Git 查询、磁盘读取、Diff 计算与状态写入，避免并发竞争。
   - 外部事件通过 `Alarm(POOLED_THREAD)` 去抖：Git 仓库变化 `200ms`、VFS 变更 `350ms`、编辑器文档编辑 `120ms`。
2. **代数栅栏（Generation Fencing）防过期状态**：
   - 设置或基线变更时递增 `refreshGeneration` 并清空旧进度。后台全量刷新过程中及发布结果前均检查 `generation == refreshGeneration`，过期任务直接放弃。
   - `getSnapshotForVirtualFile` 在 `!isComparisonCurrent()` 时返回 `null`，防止 UI/编辑器读取旧基线的过时高亮。
3. **EDT 与 ReadAction 约定**：
   - 在后台线程读取 `FileDocumentManager` / `Document` 内容时必须使用 `ReadAction.compute`。
   - 刷新编辑器高亮、发送 `MessageBus` UI 通知、打开编辑器或 Diff 视图均通过 `ApplicationManager.getApplication().invokeLater(...)` 切回 EDT，并检查 `project.isDisposed` / `editor.isDisposed`。
   - `EzCrGitService.findRepositoryForFile` 在 EDT 上仅调用非阻塞的 `getRepositoryForFileQuick`，避免卡顿 UI。
4. **编辑器高亮分层与场景兼容**：
   - `EzCrEditorHighlighterManager` 将行背景放在 `minOf(CARET_ROW, HighlighterLayer.SELECTION) - 15`，保证光标行与选中文本始终清晰可见。
   - 跳过 `EditorKind.CONSOLE` 和 `EditorKind.PREVIEW`；在 `EditorKind.DIFF` 中跳过整行背景色（避免遮挡原生 Diff 颜色），仅保留左侧 EzCR 边栏标记。
5. **Action 更新线程与 Dumb Mode**：
   - `plugin.xml` 注册的所有 Action 均实现 `DumbAware` 并返回 `ActionUpdateThread.BGT`；工具窗口工具栏中依赖 Swing 选中状态的内联 Action 使用 `ActionUpdateThread.EDT`。
6. **跨版本 IDE 兼容（2025.1 ~ 2026.3+）**：
   - `SetGitBranchAsBaselineAction` 同时兼容新版 `Git.Selected.Ref`（IDEA 2026.3+）、旧版 `Git.Branches` 及 `Vcs.Log.Branches` DataKey。修改 Git 菜单集成或平台 API 时，注意保持向后兼容，避免直接依赖易变内部 API。

---

## 5. 开发与改动指南

### Git 分支约定

- 本仓库默认直接在 `main` 开发和提交。需要推送时，目标是 `origin/main`。只有任务明确指定其他分支时，才使用该分支。
- Codex 云环境可能检出 `work` 等本地临时分支。开始工作前先检查当前分支及已有改动。按默认约定开发时，切到跟踪 `origin/main` 的本地 `main`，并保留已有改动和提交。

### 开发阶段的兼容性取舍
当前以最终代码结构和行为为准。除非明确要求保留某个已发布版本的数据或接口，否则直接调整模型、持久化结构和测试，移除失效实现，避免为开发中的旧设计添加迁移、双读写或回退路径。支持范围内的 IntelliJ Platform 版本仍按上文验证。

### 保持核心逻辑可单测
- 涉及 Diff 算法、锚点计算、快照统计或目录树建模的逻辑，尽量保留在纯 Kotlin 模块（`diff/`、`model/`、`EzCrFileTreeModel.kt`）中，不引入 IntelliJ Service 或 EDT 依赖，确保 JUnit 4 可毫秒级运行。

### 国际化文案 (`EzCrBundle.kt`)
- 所有用户可见文本统一通过 `EzCrBundle.msg(key, ...)` 获取。
- 新增文案 key 时，必须**同时补齐 `ZH_MESSAGES` 和 `EN_MESSAGES`**。
- 使用带参数占位符（`{0}`）的模板时，若包含字面量单引号，必须按 `MessageFormat` 规则写成双单引号 `''`（例如 `''{0}''`）。
- 新增关键文案后，建议在 `GitOutputParsingAndStateIsolationTest` 或对应模块测试中补充中英文解析断言。

### 新增或修改 Action / 快捷键
- 在 `src/main/resources/META-INF/plugin.xml` 中注册 Action、默认快捷键（`$default` keymap）及菜单挂载点。
- Action 类需实现 `DumbAware`、显式覆写 `getActionUpdateThread()`，并在 `update()` 中动态从 `EzCrBundle` 刷新 `text` 与 `description`（确保切换语言后实时生效）。
- 如增删 `plugin.xml` 中的 Action ID，请同步更新 `EditorSelectionAndPlatformIntegrationTest.testPluginIdActionsAndServicesAreRegistered`。

### 新增配置项或持久化状态
- 持久化字段添加到 `EzCrPreferences.StateBean`、`EzCrSettingsService.StateBean`、`EzCrReviewStateService` 的 `*Bean` 类或流量覆盖专用的 `CoverageHistory` 中，必须是带默认值的 `var` 属性，供 IntelliJ XML 序列化器读写。
- 仅影响 UI 展示、无需重跑 Git Diff 的配置（如 `fileListViewMode`），应提供独立 setter（参考 `setFileListViewMode`），不要走会广播 `onSettingsChanged()` 触发全量刷新的 `updateSettings`。

### 修改 Git 命令调用 (`EzCrGitService.kt`)
- 仅允许只读查询，禁止任何会修改索引、分支、提交或工作区的命令。
- 涉及文件路径输出时统一附加 `PATH_OUTPUT_CONFIG`（`core.quotepath=false`）并使用 `unescapeGitPath` 处理中文/空格/转义路径。
- 向 `git ls-files` 传递用户输入/文件树路径时，使用 `:(literal)` 前缀并配合 `VcsFileUtil.chunkArguments` 分批，防止含 `[`、`]`、`*` 等特殊字符的文件名被误解析为通配符或超长命令行报错。
- 向 `git check-ignore` 传递路径时使用 `./$path` 前缀，防止以 `:` 开头的文件名被误识别为 pathspec。

### 测试策略与验证
改动完成后至少运行 `./gradlew test`，并根据改动范围补充对应测试：
- **Diff / 锚点 / 迁移逻辑**：补充 `MyersLineDiffTest`、`LineReviewDiffEngineTest`。
- **Git 输出解析 / 状态隔离 / 国际化**：补充 `GitOutputParsingAndStateIsolationTest`。
- **目录树结构 / 压缩 / 聚合统计**：补充 `EzCrFileTreeModelTest`。
- **端到端流程 / IDE 集成 / Git 零污染**：补充 `EditorSelectionAndPlatformIntegrationTest`（可通过 `@TestOnly` 方法 `EzCrProjectService.refreshSynchronouslyForTest()` 进行确定性同步，测试结束后务必清理设置、打开的编辑器、VCS 映射与临时目录）。

### 版本发布清单

1. 新增插件功能时，必须在同一次改动中递增 `gradle.properties` 的 `pluginVersion`。修复或调整只要需要交付可安装的插件包（含测试包），也必须在打包前递增版本号；一般递增补丁版本（例如 `0.3.5` → `0.3.6`）。不要用已交付的版本号打包不同内容。
2. 在 `build.gradle.kts` 的 `changeNotes` 中为新版本记录用户可见的变化，并按需更新 `README.md`。
3. 执行 `./gradlew clean test buildPlugin` 验证测试全绿且生成 `build/distributions/ezcr-<version>.zip`。
4. 如涉及平台 API 改动，额外执行 `./gradlew verifyPlugin` 检查兼容性。
