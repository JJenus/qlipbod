package dev.qlipbod.app.android.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em

val QlipbodTypography = Typography(
    headlineLarge = TextStyle(
        fontSize = UiTokens.Type.h1SizeMobileSp.sp,
        fontWeight = FontWeight(UiTokens.Type.h1Weight),
        letterSpacing = UiTokens.Type.h1LetterSpacingEm.em,
    ),
    titleLarge = TextStyle(
        fontSize = UiTokens.Type.h2SizeSp.sp,
        fontWeight = FontWeight(UiTokens.Type.h2Weight),
        letterSpacing = UiTokens.Type.h2LetterSpacingEm.em,
    ),
    titleMedium = TextStyle(
        fontSize = UiTokens.Type.h3SizeSp.sp,
        fontWeight = FontWeight(UiTokens.Type.h3Weight),
    ),
    bodyLarge = TextStyle(
        fontSize = UiTokens.Type.bodySizeSp.coerceAtLeast(12).sp,
        lineHeight = (UiTokens.Type.bodySizeSp * UiTokens.Type.bodyLineHeight).sp,
    ),
    bodyMedium = TextStyle(
        fontSize = UiTokens.Type.bodySizeSp.coerceAtLeast(12).sp,
        lineHeight = (UiTokens.Type.bodySizeSp * UiTokens.Type.bodyLineHeight).sp,
    ),
    labelMedium = TextStyle(
        fontSize = UiTokens.Type.metaSizeSp.coerceAtLeast(12).sp,
        lineHeight = (UiTokens.Type.metaSizeSp * UiTokens.Type.metaLineHeight).coerceAtLeast(18f).sp,
        fontWeight = FontWeight.SemiBold,
    ),
)
