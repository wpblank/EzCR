import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jetbrains.intellij.platform.gradle.tasks.PrepareSandboxTask

plugins {
    alias(libs.plugins.kotlin)
    alias(libs.plugins.intellijPlatform)
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        apiVersion.set(KotlinVersion.KOTLIN_2_1)
        languageVersion.set(KotlinVersion.KOTLIN_2_1)
    }
}

repositories {
    maven("https://repo.huaweicloud.com/repository/maven/")
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

val ezcrJacocoVersion = "0.8.14"
val ezcrJacocoAgent by configurations.creating {
    isTransitive = false
    isCanBeConsumed = false
}

dependencies {
    ezcrJacocoAgent("org.jacoco:org.jacoco.agent:$ezcrJacocoVersion:runtime")
    implementation("org.jacoco:org.jacoco.core:$ezcrJacocoVersion")
    intellijPlatform {
        intellijIdeaCommunity(providers.gradleProperty("platformVersion")) {
            useInstaller = false
        }
        bundledPlugin("Git4Idea")
        bundledPlugin("com.intellij.java")
        testFramework(org.jetbrains.intellij.platform.gradle.TestFrameworkType.Platform)
    }
    testImplementation(libs.junit)
}

intellijPlatform {
    pluginConfiguration {
        id = "pub.izumi.ezcr"
        name = "EzCR - Easy Code Review"
        version = project.version.toString()
        description = """
            Lightweight, line-level Code Review assistant for IntelliJ-based IDEs.<br/>
            Select a <b>branch or commit in IDEA's Git History (Git Log)</b> to compare with your working tree,
            and mark changed lines as <b>Reviewed</b> or <b>Unreviewed</b> directly in the editor.<br/><br/>
            <ul>
                <li><b>Create Baseline from Git History:</b> Follow the tip of a local or remote-tracking branch, or pin any commit as your Review Baseline.</li>
                <li><b>Project review data:</b> Baselines and review progress are saved in .idea/ezcr.xml. Display and comparison preferences are shared across projects.</li>
                <li><b>Three Clear Visual States:</b> Normal baseline code, Changed &amp; Unreviewed lines, and Changed &amp; Reviewed lines.</li>
                <li><b>Quick Actions &amp; Shortcuts:</b> Select single or multiple lines and right-click (or press shortcuts) to mark or release review status.</li>
            </ul>
        """.trimIndent()
        changeNotes = """
            <h3>0.3.10</h3>
            <ul>
                <li>Ordinary Debug continues with the original JVM arguments when EzCR cannot attach its coverage agent.</li>
                <li>Coverage controls follow the selected Review project. Search files by path and distinguish unknown coverage from fully executed changes in the filtered list.</li>
            </ul>
            <h3>0.3.9</h3>
            <ul>
                <li>Collect coverage continuously and keep it across Debug launches per Review project.</li>
                <li>Clear and pause coverage independently for each Review project.</li>
            </ul>
            <h3>0.3.8</h3>
            <ul>
                <li>Finish a recording and keep the final coverage snapshot without stopping the application.</li>
                <li>Improve coverage launch and refresh diagnostics and recognize local Spring Boot configurations.</li>
            </ul>
            <h3>0.3.7</h3>
            <ul>
                <li>Switch between Review and Traffic Coverage without mixing their editor decorations.</li>
                <li>Record local Java Debug coverage and refresh changed-line hits without stopping the application.</li>
            </ul>
            <h3>0.3.6</h3>
            <ul>
                <li>Put Mark Selected File(s) Reviewed first in the EzCR file context menu, ahead of open and compare actions.</li>
                <li>Preserve the active comparison when IntelliJ repeats an unchanged Git repository mapping notification.</li>
            </ul>
            <h3>0.3.5</h3>
            <ul>
                <li>Scan filenames and aligned review counts in the file list, with paths and line changes on a second line.</li>
                <li>Recognize pending, partial, and completed reviews with the same markers in the list and compact directory tree.</li>
            </ul>
            <h3>0.3.4</h3>
            <ul>
                <li>Mark or release only the changes touched by each caret or selection, including deletion boundaries.</li>
                <li>Recheck ambiguous deletion blocks and changed deleted files when the baseline advances.</li>
                <li>See baseline line numbers for deletions and open large changes in the full diff from a bounded gutter preview.</li>
            </ul>
            <h3>0.3.3</h3>
            <ul>
                <li>Follow the IDE interface language by default, or switch EzCR between Simplified Chinese and English in its settings.</li>
            </ul>
            <h3>0.3.2</h3>
            <ul>
                <li>Keep unchanged Review backgrounds and gutter markers visible while editing and refreshing comparisons.</li>
                <li>Refresh only the affected files when the editor saves ordinary changes.</li>
            </ul>
            <h3>0.3.1</h3>
            <ul>
                <li>Locate the current editor file in the EzCR list or directory tree.</li>
                <li>Show or hide editor Review markers from the tool window while keeping Review progress active.</li>
                <li>Keep the project and baseline together in narrow sidebars and simplify Review counts in both views.</li>
                <li>Use the IDE's Git Fetch to update remote refs. Refresh the comparison from the EzCR toolbar.</li>
            </ul>
            <h3>0.3.0</h3>
            <ul>
                <li>Follow a baseline branch or pin a commit, including historical commits without a branch label.</li>
                <li>Review projects become active on checkout. Use the project menu to delete a project and its review history.</li>
                <li>See review progress as text and baseline refreshes as a small activity icon with a file count.</li>
            </ul>
            <h3>0.2.1</h3>
            <ul>
                <li>Select review projects by name and see their fixed development and baseline branches. Deleting a project clears its local review history.</li>
            </ul>
            <h3>0.2.0</h3>
            <ul>
                <li>Save named review projects for each development branch and restore their baselines and review marks on checkout.</li>
                <li>Manage projects per repository from the EzCR tool window or status bar. Existing workspace comparisons migrate automatically.</li>
            </ul>
            <h3>0.1.3</h3>
            <ul>
                <li>Compare the selected branch's latest commit with the working tree, including uncommitted edits.</li>
                <li>Switch between a flat list and a directory tree for changed files in the EzCR Review tool window.</li>
                <li>Expand or collapse all directories and mark or release review for all files in a selected directory.</li>
            </ul>
            <h3>0.1.2</h3>
            <ul>
                <li>Compare Git-tracked files by default. Untracked files can be enabled in project settings.</li>
            </ul>
            <h3>0.1.1</h3>
            <ul>
                <li>Fix baseline refresh compatibility with IntelliJ IDEA 2026.3.</li>
                <li>Honor Git ignore rules, read baseline files in batches, and display refresh progress.</li>
            </ul>
            <h3>0.1.0</h3>
            <ul>
                <li>Create or switch Review Baselines directly from any branch or commit in IDEA Git History (Git Log) or Git Branches popup.</li>
                <li>Line-level three-state editor highlighting, interactive hunk diff preview popup, and scrollbar overview stripes.</li>
                <li>Multi-line selection right-click actions and customizable Keymap shortcuts for marking/releasing review.</li>
                <li>EzCR Tool Window, Status Bar widget, Project View indicators, and zero interference with local Git state.</li>
            </ul>
        """.trimIndent()
        vendor {
            name = "izumi"
            url = "https://github.com/wpblank/ezcr"
        }
        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = provider { null }
        }
    }

    buildSearchableOptions = false
}

tasks.withType<PrepareSandboxTask>().configureEach {
    from(ezcrJacocoAgent) {
        into("${intellijPlatform.projectName.get()}/coverage")
        rename { "jacocoagent.jar" }
    }
    from("third-party") {
        into("${intellijPlatform.projectName.get()}/third-party")
    }
}

tasks.test {
    dependsOn(ezcrJacocoAgent)
    val fixtureJdk = javaToolchains.compilerFor { languageVersion = JavaLanguageVersion.of(21) }
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf(
            "-Dezcr.jacoco.agent=${ezcrJacocoAgent.singleFile.absolutePath}",
            "-Dezcr.fixture.jdk=${fixtureJdk.get().metadata.installationPath.asFile.absolutePath}"
        )
    })
}
