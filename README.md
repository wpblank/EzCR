# EzCR - Easy Code Review (IDEA 代码自检 / 分支基线 Review 插件)

- **Plugin ID**: `pub.izumi.ezcr`

**EzCR** 是一款轻量、简洁、精准到**行级别 (Line-Level)** 的 JetBrains IDE（IntelliJ IDEA、GoLand、PyCharm、WebStorm 等）代码 Review 插件。  
你可以在 **IDEA 的 Git 历史 (`Git -> Log`) 界面中选择本地或远程跟踪分支创建 Review 基线**。EzCR 将该分支的最新提交与当前工作区对比，并进行行级已审 / 未审标注。

---

## 核心使用流程

### 第一步：在 IDEA Git 历史中选择分支创建 Review 基线
支持在 IDEA 的多个原生入口为当前开发分支创建基线（不绑定固定 `master` 分支）：
1. **Git 历史左侧分支树 (`Git -> Log` 左侧 Branches 列表)**：
   - 在任意远端分支（如 `origin/release-2.0`、`origin/develop`、`origin/master`）或本地分支上**右键** -> 点击 **`EzCR: 以分支 'xxx' 创建 Review 基线`**。
2. **Git 历史中间提交记录列表 (`Git -> Log` 提交图)**：
   - 在带有分支名称的提交记录上**右键** -> 点击 **`EzCR: 以分支 'xxx' 创建 Review 基线`**。
3. **顶部/底部 Git 分支弹窗 或 `EzCR Review` 面板**：
   - 在分支菜单或底部 `EzCR Review` 面板左上角下拉框中为新项目选择基线；Review 结束后也可随时点击 **`关闭当前 Review 基线`**。

### 在同一仓库并行 Review 多个项目

每个本地开发分支可以绑定一个 Review 项目。比如，在 `feature/orders` 上选择 `origin/release`，EzCR 会将这对分支保存为**默认项目**。切到 `feature/payments` 后，面板会清空；选择基线时输入「支付改造」，即可开始独立 Review。切回 `feature/orders` 会自动恢复默认项目和原有进度。

- 在 EzCR 面板的基线下拉菜单或状态栏的「管理 Review 项目」中打开「已保存的项目」，可以查看分支配对、重命名项目，或恢复当前分支上手动关闭的基线。
- 创建项目时绑定开发分支和基线分支。需要调整基线时，打开「已保存的项目」→ 当前开发分支的项目 →「更改基线…」，选择新分支并确认。旧标记保留在原分支组合中，新组合有自己的进度；换回原基线可继续之前的 Review。关闭和恢复对比都会保留绑定。
- 每个 Git 仓库独立保存绑定。检出单个提交（detached HEAD）会暂停该仓库的 Review，检出已绑定的本地分支即可恢复。
- 升级时，旧基线会成为当前开发分支的默认项目。曾对同一基线留下已审记录的其他开发分支，会以分支名恢复为独立项目。

### 第二步：编辑器三态代码展示与多行框选标注
| 代码行状态 | 编辑器表现 | 含义 |
| :--- | :--- | :--- |
| **普通基线代码** | 保持编辑器原始正常样式，无背景色与边栏干扰 | 与所选基线一致、未发生改动的代码 |
| **改动 · 未 Review** | 柔和暖琥珀色整行背景 + 行号左侧橙色竖条 + 右侧滚动条刻度 | 相对基线新增或修改、**尚未确认**的代码行 |
| **改动 · 已 Review** | 清爽薄荷绿/森林绿背景 + 行号左侧绿色竖条 | 已经人工检查确认无误的代码行 |
| *(附加)* **纯删除代码块** | 行号左侧小三角标记（橙色未审 / 绿色已审） | 相对基线被整段删除的代码，点击可预览被删原代码并标记已审 |

- **单行 / 多行框选右键操作**：
  - 光标停在某行或鼠标框选多行代码（未改动的基线行会自动忽略），**右键**即可点击：
    - `EzCR: 标记为已 Review`（默认快捷键 `Alt + Shift + R`）
    - `EzCR: 释放 Review (恢复未审)`（默认快捷键 `Alt + Shift + U`）
    - 切换状态（`Alt + Shift + K`）、跳转下一处/上一处未审改动（`Alt + Shift + .` / `Alt + Shift + ,`）、与基线并排 Diff（`Alt + Shift + D`）
- **快捷键自定义**：在 `Settings -> Keymap` 中搜索 `EzCR`（或从 `Settings -> Tools -> EzCR Code Review` 一键跳转）即可自定义所有快捷键。

---

## 核心细节保障
- **与本地 Git 状态 100% 互不干扰**：所有基线配置与已审记录仅保存在本地 IDE 工作区 (`WORKSPACE_FILE`) 中，绝不修改 `.git/index`、提交历史、`git notes` 或工作区文件。
- **抗行号偏移 & 二次编辑自动重审**：上方增删代码导致下方行号平移时，已 Review 行保持不变；若某行已 Review 代码自身被再次修改，自动变回未 Review。
- **工作区对比分支最新提交**。差异包含当前分支上已提交的改动、暂存和未暂存的改动，以及编辑器内未保存的修改。远程跟踪分支以本地最近获取的提交为准。

---

## 构建与安装

```bash
./gradlew clean test buildPlugin
```

打包产物路径：
```text
build/distributions/ezcr-<version>.zip
```
在 IDEA 中打开 `Settings -> Plugins -> ⚙️ -> Install Plugin from Disk...`，选择上述 `.zip` 文件即可安装。
