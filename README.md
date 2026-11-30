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
   - 在分支菜单中设置基线，或在 `EzCR Review` 面板点击 **选择项目 → 为当前开发分支创建项目**，再选择基线。

### 在同一仓库并行 Review 多个项目

每个本地开发分支可以绑定一个 Review 项目。比如，在 `feature/orders` 上选择 `origin/release`，EzCR 会将这对分支保存为**默认项目**。切到 `feature/payments` 后，面板会清空；选择基线时输入「支付改造」，即可开始独立 Review。切回 `feature/orders` 会自动恢复默认项目和原有进度。

- 面板按名称选择项目并显示开发分支与基线，例如 `feature/orders → origin/release`。底部宽窗口中，项目选择和工具栏并排显示，侧边栏变窄时自动分行。文件列表和进度对应所选项目。选中其他开发分支的项目时，面板会提示检出该分支。
- 项目创建后分支组合固定。已审标记记录的是该组合中具体的改动。切换 Git 开发分支后，EzCR 展示新分支自己保存的 Review 进度。未绑定项目或处于 detached HEAD 时会暂停该仓库的 Review。
- 从项目菜单可以重命名、关闭或删除项目。关闭后可恢复进度。确认删除后，该项目在所有基线下的本地已审记录都会清除。在同一开发分支上重新创建项目会从未审开始。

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
- **跨项目共用偏好**。语言、配色、高亮、列表或树形视图，以及包含未跟踪文件、忽略首尾空白等对比选项，统一保存在 IDE 用户配置目录的 `options/ezcr.xml`。
- **项目独立保存进度**。Review 项目名称、分支绑定与已审记录保存在当前项目的 `.idea/ezcr.xml`。从旧版升级后，首次使用时需重新选择基线，已审进度从头记录。若仓库跟踪部分 `.idea` 配置，可单独忽略 `.idea/ezcr.xml`，将个人进度留在本地。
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
