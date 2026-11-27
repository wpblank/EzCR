package pub.izumi.ezcr.ui

import com.intellij.openapi.project.Project
import com.intellij.ui.JBColor
import pub.izumi.ezcr.state.EzCrSettingsService
import java.awt.Color

/**
 * Theme-aware color palette for EzCR editor highlights, gutter bars, scrollbar stripes, and badges.
 * Automatically adapts to Light (IntelliJ Light / Islands Light) and Dark (Darcula / New UI Dark) themes.
 */
object EzCrColors {

    // Default Light & Dark colors
    val DEFAULT_UNREVIEWED_BG_LIGHT = Color(0xFFF3D6) // Soft warm amber cream
    val DEFAULT_UNREVIEWED_BG_DARK = Color(0x3D2D14)  // Subtle warm amber-brown
    val DEFAULT_UNREVIEWED_GUTTER_LIGHT = Color(0xE08600)
    val DEFAULT_UNREVIEWED_GUTTER_DARK = Color(0xF59E0B)

    val DEFAULT_REVIEWED_BG_LIGHT = Color(0xE8F7EE)   // Calm soft mint green
    val DEFAULT_REVIEWED_BG_DARK = Color(0x183123)    // Subtle deep forest green
    val DEFAULT_REVIEWED_GUTTER_LIGHT = Color(0x1F9D55)
    val DEFAULT_REVIEWED_GUTTER_DARK = Color(0x34D399)

    fun unreviewedLineBackground(project: Project): Color {
        val s = EzCrSettingsService.getInstance(project).currentState
        val isDark = !JBColor.isBright()
        val customRgb = if (isDark) s.customUnreviewedBgDarkRgb else s.customUnreviewedBgLightRgb
        if (customRgb != -1) return Color(customRgb)
        return JBColor(DEFAULT_UNREVIEWED_BG_LIGHT, DEFAULT_UNREVIEWED_BG_DARK)
    }

    fun unreviewedGutterColor(project: Project): Color {
        val s = EzCrSettingsService.getInstance(project).currentState
        if (s.customUnreviewedGutterRgb != -1) return Color(s.customUnreviewedGutterRgb)
        return JBColor(DEFAULT_UNREVIEWED_GUTTER_LIGHT, DEFAULT_UNREVIEWED_GUTTER_DARK)
    }

    fun reviewedLineBackground(project: Project): Color {
        val s = EzCrSettingsService.getInstance(project).currentState
        val isDark = !JBColor.isBright()
        val customRgb = if (isDark) s.customReviewedBgDarkRgb else s.customReviewedBgLightRgb
        if (customRgb != -1) return Color(customRgb)
        return JBColor(DEFAULT_REVIEWED_BG_LIGHT, DEFAULT_REVIEWED_BG_DARK)
    }

    fun reviewedGutterColor(project: Project): Color {
        val s = EzCrSettingsService.getInstance(project).currentState
        if (s.customReviewedGutterRgb != -1) return Color(s.customReviewedGutterRgb)
        return JBColor(DEFAULT_REVIEWED_GUTTER_LIGHT, DEFAULT_REVIEWED_GUTTER_DARK)
    }

    val BADGE_REVIEWED_FG: Color = JBColor(Color(0x1B7F46), Color(0x3FB950))
    val BADGE_UNREVIEWED_FG: Color = JBColor(Color(0xB45309), Color(0xF59E0B))
    val BADGE_DELETED_FG: Color = JBColor(Color(0xB91C1C), Color(0xF87171))
}
