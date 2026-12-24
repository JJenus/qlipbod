package dev.qlipbod.app.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

data class QlipbodColors(
    val background: Color,
    val surface: Color,
    val ink: Color,
    val muted: Color,
    val line: Color,
    val lineSoft: Color,
    val accent: Color,
    val accentSoft: Color,
    val accentSoftBorder: Color,
    val success: Color,
    val successBg: Color,
    val warning: Color,
    val warningBg: Color,
    val danger: Color,
    val dangerBg: Color,
    val neutralBg: Color,
    val neutralFg: Color,
    val secondaryButtonBg: Color,
    val secondaryButtonFg: Color,
    val iconButtonBg: Color,
    val iconButtonFg: Color,
    val navInactive: Color,
    val sectionLabel: Color,
    val eyebrow: Color,
    val toggleOff: Color,
    val noticeBg: Color,
    val noticeBorder: Color,
    val noticeFg: Color,
    val scrim: Color,
    val toastBg: Color,
    val heroGradient: List<Color>,
    val heroMuted: Color,
    val heroOnline: Color,
    val heroOnlineDot: Color,
    val accentButtonFg: Color,
)

data class QlipbodShapes(
    val panel: Shape,
    val hero: Shape,
    val stat: Shape,
    val settingLink: Shape,
    val modal: Shape,
    val button: Shape,
    val field: Shape,
    val notice: Shape,
    val pill: Shape,
)

private fun lightColors() = QlipbodColors(
    background = Color(UiTokens.Light.background),
    surface = Color(UiTokens.Light.surface),
    ink = Color(UiTokens.Light.ink),
    muted = Color(UiTokens.Light.muted),
    line = Color(UiTokens.Light.line),
    lineSoft = Color(UiTokens.Light.lineSoft),
    accent = Color(UiTokens.Light.accent),
    accentSoft = Color(UiTokens.Light.accentSoft),
    accentSoftBorder = Color(UiTokens.Light.accentSoftBorder),
    success = Color(UiTokens.Light.success),
    successBg = Color(UiTokens.Light.successBg),
    warning = Color(UiTokens.Light.warning),
    warningBg = Color(UiTokens.Light.warningBg),
    danger = Color(UiTokens.Light.danger),
    dangerBg = Color(UiTokens.Light.dangerBg),
    neutralBg = Color(UiTokens.Light.neutralBg),
    neutralFg = Color(UiTokens.Light.neutralFg),
    secondaryButtonBg = Color(UiTokens.Light.secondaryButtonBg),
    secondaryButtonFg = Color(UiTokens.Light.secondaryButtonFg),
    iconButtonBg = Color(UiTokens.Light.iconButtonBg),
    iconButtonFg = Color(UiTokens.Light.iconButtonFg),
    navInactive = Color(UiTokens.Light.navInactive),
    sectionLabel = Color(UiTokens.Light.sectionLabel),
    eyebrow = Color(UiTokens.Light.eyebrow),
    toggleOff = Color(UiTokens.Light.toggleOff),
    noticeBg = Color(UiTokens.Light.noticeBg),
    noticeBorder = Color(UiTokens.Light.noticeBorder),
    noticeFg = Color(UiTokens.Light.noticeFg),
    scrim = Color(UiTokens.Light.scrim),
    toastBg = Color(UiTokens.Light.toastBg),
    heroGradient = listOf(
        Color(UiTokens.Light.heroGradientStart),
        Color(UiTokens.Light.heroGradientMiddle),
        Color(UiTokens.Light.heroGradientEnd),
    ),
    heroMuted = Color(UiTokens.Light.heroMuted),
    heroOnline = Color(UiTokens.Light.heroOnline),
    heroOnlineDot = Color(UiTokens.Light.heroOnlineDot),
    accentButtonFg = Color(UiTokens.Light.accentButtonFg),
)

private fun darkColors() = QlipbodColors(
    background = Color(UiTokens.Dark.background),
    surface = Color(UiTokens.Dark.surface),
    ink = Color(UiTokens.Dark.ink),
    muted = Color(UiTokens.Dark.muted),
    line = Color(UiTokens.Dark.line),
    lineSoft = Color(UiTokens.Dark.lineSoft),
    accent = Color(UiTokens.Dark.accent),
    accentSoft = Color(UiTokens.Dark.accentSoft),
    accentSoftBorder = Color(UiTokens.Dark.accentSoftBorder),
    success = Color(UiTokens.Dark.success),
    successBg = Color(UiTokens.Dark.successBg),
    warning = Color(UiTokens.Dark.warning),
    warningBg = Color(UiTokens.Dark.warningBg),
    danger = Color(UiTokens.Dark.danger),
    dangerBg = Color(UiTokens.Dark.dangerBg),
    neutralBg = Color(UiTokens.Dark.neutralBg),
    neutralFg = Color(UiTokens.Dark.neutralFg),
    secondaryButtonBg = Color(UiTokens.Dark.secondaryButtonBg),
    secondaryButtonFg = Color(UiTokens.Dark.secondaryButtonFg),
    iconButtonBg = Color(UiTokens.Dark.iconButtonBg),
    iconButtonFg = Color(UiTokens.Dark.iconButtonFg),
    navInactive = Color(UiTokens.Dark.navInactive),
    sectionLabel = Color(UiTokens.Dark.sectionLabel),
    eyebrow = Color(UiTokens.Dark.eyebrow),
    toggleOff = Color(UiTokens.Dark.toggleOff),
    noticeBg = Color(UiTokens.Dark.noticeBg),
    noticeBorder = Color(UiTokens.Dark.noticeBorder),
    noticeFg = Color(UiTokens.Dark.noticeFg),
    scrim = Color(UiTokens.Dark.scrim),
    toastBg = Color(UiTokens.Dark.toastBg),
    heroGradient = listOf(
        Color(UiTokens.Dark.heroGradientStart),
        Color(UiTokens.Dark.heroGradientMiddle),
        Color(UiTokens.Dark.heroGradientEnd),
    ),
    heroMuted = Color(UiTokens.Dark.heroMuted),
    heroOnline = Color(UiTokens.Dark.heroOnline),
    heroOnlineDot = Color(UiTokens.Dark.heroOnlineDot),
    accentButtonFg = Color(UiTokens.Dark.accentButtonFg),
)

private val LightShapes = QlipbodShapes(
    panel = RoundedCornerShape(UiTokens.Radius.panelDp.dp),
    hero = RoundedCornerShape(UiTokens.Radius.heroDp.dp),
    stat = RoundedCornerShape(UiTokens.Radius.statDp.dp),
    settingLink = RoundedCornerShape(UiTokens.Radius.settingLinkDp.dp),
    modal = RoundedCornerShape(UiTokens.Radius.modalDp.dp),
    button = RoundedCornerShape(UiTokens.Radius.buttonDp.dp),
    field = RoundedCornerShape(UiTokens.Radius.fieldDp.dp),
    notice = RoundedCornerShape(UiTokens.Radius.noticeDp.dp),
    pill = RoundedCornerShape(UiTokens.Radius.pillDp.dp),
)

private val LocalQlipbodColors = staticCompositionLocalOf { lightColors() }
private val LocalQlipbodShapes = staticCompositionLocalOf { LightShapes }

object QlipbodTheme {
    val colors: QlipbodColors
        @Composable get() = LocalQlipbodColors.current

    val shapes: QlipbodShapes
        @Composable get() = LocalQlipbodShapes.current
}

@Composable
fun QlipbodTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) darkColors() else lightColors()
    val materialColors = if (darkTheme) {
        darkColorScheme(
            primary = colors.accent,
            onPrimary = colors.accentButtonFg,
            secondary = colors.success,
            background = colors.background,
            onBackground = colors.ink,
            surface = colors.surface,
            onSurface = colors.ink,
            outline = colors.line,
            error = colors.danger,
            onError = colors.accentButtonFg,
        )
    } else {
        lightColorScheme(
            primary = colors.accent,
            onPrimary = colors.accentButtonFg,
            secondary = colors.success,
            background = colors.background,
            onBackground = colors.ink,
            surface = colors.surface,
            onSurface = colors.ink,
            outline = colors.line,
            error = colors.danger,
            onError = colors.accentButtonFg,
        )
    }

    CompositionLocalProvider(
        LocalQlipbodColors provides colors,
        LocalQlipbodShapes provides LightShapes,
    ) {
        MaterialTheme(colorScheme = materialColors, typography = QlipbodTypography, content = content)
    }
}

@Composable
fun QlipbodSystemTheme(content: @Composable () -> Unit) {
    QlipbodTheme(darkTheme = isSystemInDarkTheme(), content = content)
}

@Composable
@androidx.compose.ui.tooling.preview.Preview(name = "Qlipbod dark")
private fun DarkThemePreview() {
    QlipbodTheme(darkTheme = true) {}
}

@Composable
@androidx.compose.ui.tooling.preview.Preview(name = "Qlipbod light")
private fun LightThemePreview() {
    QlipbodTheme(darkTheme = false) {}
}
