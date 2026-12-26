package com.kladde.app.design

import android.animation.ValueAnimator
import android.view.inputmethod.EditorInfo
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kladde.app.R

@Immutable
data class KladdeColors(
    val canvas: Color,
    val raisedPanel: Color,
    val chipBackground: Color,
    val hairline: Color,
    val mainText: Color,
    val secondaryText: Color,
    val accent: Color,
    val destructive: Color,
    val isDark: Boolean,
    // Day overview and metadata
    val pillWeatherBg: Color,
    val pillWeatherFg: Color,
    val pillStepsBg: Color,
    val pillStepsFg: Color,
    val pillEntriesBg: Color,
    val pillEntriesFg: Color,
    val pillPhotosBg: Color,
    val pillPhotosFg: Color,
    val pillEventsBg: Color,
    val pillEventsFg: Color,
    val pillWorkoutBg: Color,
    val pillWorkoutFg: Color,
    val tertiaryText: Color = secondaryText,
    val ambientShadow: Color = hairline,
    val moodVeryBad: Color = Color(0xFFB8B8C8),
    val moodBad: Color = Color(0xFF7EB6F6),
    val moodOkay: Color = Color(0xFF67D5DE),
    val moodGood: Color = Color(0xFF8FD96A),
    val moodVeryGood: Color = Color(0xFFFF9666),
    val moodInk: Color = Color(0xFF111118),
    val moodRingMissing: Color = secondaryText,
    // Mood ring strokes
    val moodRingVeryBad: Color = Color(0xFF525266),
    val moodRingBad: Color = Color(0xFF1D5699),
    val moodRingOkay: Color = Color(0xFF0F6B73),
    val moodRingGood: Color = Color(0xFF2C6B18),
    val moodRingVeryGood: Color = Color(0xFFA83E14),
    val wash: Color = chipBackground,
    val controlOutline: Color = secondaryText,
) {
    // On a tinted surface these roles retain 4.5:1 for text and 3:1 for meaningful boundaries.
    val accentInk = if (isDark) Color(0xFF78A0FF) else Color(0xFF1A4EC4)
    val destructiveInk = if (isDark) Color(0xFFFF554B) else Color(0xFFCB2020)
    val boundaryInk = secondaryText

    fun floatingPanel(useTranslucent: Boolean): Color = if (useTranslucent) raisedPanel.copy(alpha = 0.94f) else raisedPanel

    fun moodFill(mood: Int): Color =
        when (mood) {
            1 -> moodVeryBad
            2 -> moodBad
            3 -> moodOkay
            4 -> moodGood
            5 -> moodVeryGood
            else -> chipBackground
        }

    fun moodRingColor(mood: Int): Color =
        when (mood) {
            1 -> moodRingVeryBad
            2 -> moodRingBad
            3 -> moodRingOkay
            4 -> moodRingGood
            5 -> moodRingVeryGood
            else -> moodRingMissing
        }
}

val KladdeLightColors =
    KladdeColors(
        isDark = false,
        canvas = Color(0xFFFAF9F5),
        raisedPanel = Color(0xFFFFFFFF),
        chipBackground = Color(0xFFF2F0EA),
        wash = Color(0xFFECEAE3),
        hairline = Color(0x14000000),
        controlOutline = Color(0xFF7C7972),
        mainText = Color(0xFF111114),
        secondaryText = Color(0xFF55555E),
        tertiaryText = Color(0xFF62626B),
        accent = Color(0xFF2058DC),
        destructive = Color(0xFFC92424),
        ambientShadow = Color(0x12000000),
        pillWeatherBg = Color(0xFFF2F0EA),
        pillWeatherFg = Color(0xFF111114),
        pillStepsBg = Color(0xFFF2F0EA),
        pillStepsFg = Color(0xFF111114),
        pillEntriesBg = Color(0xFFF2F0EA),
        pillEntriesFg = Color(0xFF111114),
        pillPhotosBg = Color(0xFFF2F0EA),
        pillPhotosFg = Color(0xFF111114),
        pillEventsBg = Color(0xFFF2F0EA),
        pillEventsFg = Color(0xFF111114),
        pillWorkoutBg = Color(0xFFF2F0EA),
        pillWorkoutFg = Color(0xFF111114),
    )

val KladdeDarkColors =
    KladdeColors(
        isDark = true,
        canvas = Color(0xFF000000),
        raisedPanel = Color(0xFF121215),
        chipBackground = Color(0xFF1B1B20),
        wash = Color(0xFF25252C),
        hairline = Color(0x1AFFFFFF),
        controlOutline = Color(0xFF7E7E8A),
        mainText = Color(0xFFF4F4F6),
        secondaryText = Color(0xFF94949E),
        tertiaryText = Color(0xFF8F8F99),
        accent = Color(0xFF5B8CFF),
        destructive = Color(0xFFFF554B),
        ambientShadow = Color(0x40000000),
        pillWeatherBg = Color(0xFF1B1B20),
        pillWeatherFg = Color(0xFFF4F4F6),
        pillStepsBg = Color(0xFF1B1B20),
        pillStepsFg = Color(0xFFF4F4F6),
        pillEntriesBg = Color(0xFF1B1B20),
        pillEntriesFg = Color(0xFFF4F4F6),
        pillPhotosBg = Color(0xFF1B1B20),
        pillPhotosFg = Color(0xFFF4F4F6),
        pillEventsBg = Color(0xFF1B1B20),
        pillEventsFg = Color(0xFFF4F4F6),
        pillWorkoutBg = Color(0xFF1B1B20),
        pillWorkoutFg = Color(0xFFF4F4F6),
        moodRingVeryBad = Color(0xFFC4C4D4),
        moodRingBad = Color(0xFF8EC2FA),
        moodRingOkay = Color(0xFF7EE0E8),
        moodRingGood = Color(0xFFA3E380),
        moodRingVeryGood = Color(0xFFFFA67D),
        moodRingMissing = Color(0xFF94949E),
    )

val GeistSans =
    FontFamily(
        Font(R.font.geist_regular, FontWeight.Normal),
        Font(R.font.geist_medium, FontWeight.Medium),
        Font(R.font.geist_semibold, FontWeight.SemiBold),
        Font(R.font.geist_bold, FontWeight.Bold),
    )
val GeistMono =
    FontFamily(
        Font(R.font.geist_mono_regular, FontWeight.Normal),
        Font(R.font.geist_mono_medium, FontWeight.Medium),
    )

@Immutable
data class KladdeTypography(
    val hero: TextStyle =
        TextStyle(
            fontFamily = GeistSans,
            fontWeight = FontWeight.Bold,
            fontSize = 28.sp,
            lineHeight = 33.sp,
            letterSpacing = (-0.7).sp,
        ),
    val section: TextStyle =
        TextStyle(
            fontFamily = GeistSans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 19.sp,
            lineHeight = 24.sp,
            letterSpacing = (-0.35).sp,
        ),
    val rowTitle: TextStyle =
        TextStyle(
            fontFamily = GeistSans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            letterSpacing = (-0.2).sp,
        ),
    val body: TextStyle =
        TextStyle(
            fontFamily = GeistSans,
            fontWeight = FontWeight.Normal,
            fontSize = 15.5.sp,
            lineHeight = 23.5.sp,
            letterSpacing = (-0.1).sp,
        ),
    val monoMeta: TextStyle =
        TextStyle(
            fontFamily = GeistMono,
            fontWeight = FontWeight.Medium,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            letterSpacing = (0.2).sp,
            fontFeatureSettings = "tnum",
        ),
    val secondary: TextStyle =
        TextStyle(
            fontFamily = GeistSans,
            fontWeight = FontWeight.Normal,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            letterSpacing = (0).sp,
        ),
    val chip: TextStyle =
        TextStyle(
            fontFamily = GeistSans,
            fontWeight = FontWeight.Medium,
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            letterSpacing = (-0.05).sp,
        ),
)

object KladdeSpacing {
    val maxContentWidth: Dp = 560.dp
    val screenGutter: Dp = 16.dp
    val composerInset: Dp = 12.dp
    val compact: Dp = 4.dp
    val control: Dp = 8.dp
    val avatarGap: Dp = 12.dp
    val rowGroup: Dp = 16.dp
    val section: Dp = 24.dp
    val dayGap: Dp = 40.dp
    val minTouchTarget: Dp = 48.dp
    val feedAvatar: Dp = 36.dp
    val inlineAvatar: Dp = 18.dp
    val heroAvatar: Dp = 104.dp
    val moodFace: Dp = 84.dp
    val imageCorner: Dp = 14.dp
    val nestedPreviewCorner: Dp = 12.dp
    val composerCorner: Dp = 28.dp
    val sheetCorner: Dp = 28.dp
}

object KladdeSprings {
    val snappy = spring<Float>(dampingRatio = .78f, stiffness = 560f)
    val bouncy = spring<Float>(dampingRatio = .65f, stiffness = 420f)
    val fluid = spring<Float>(dampingRatio = .85f, stiffness = 340f)
}

private val albumType = KladdeTypography()
private val albumMaterialType =
    with(albumType) {
        Typography(
            displayLarge = hero,
            displayMedium = hero,
            displaySmall = hero,
            headlineLarge = hero,
            headlineMedium = section,
            headlineSmall = section,
            titleLarge = section,
            titleMedium = rowTitle,
            titleSmall = rowTitle,
            bodyLarge = body,
            bodyMedium = body,
            bodySmall = secondary,
            labelLarge = rowTitle,
            labelMedium = chip,
            labelSmall = chip,
        )
    }

private fun KladdeColors.materialScheme() =
    (if (isDark) darkColorScheme() else lightColorScheme()).copy(
        primary = accent,
        onPrimary = canvas,
        primaryContainer = wash,
        onPrimaryContainer = accentInk,
        secondary = secondaryText,
        onSecondary = canvas,
        secondaryContainer = chipBackground,
        onSecondaryContainer = mainText,
        tertiary = pillWorkoutFg,
        onTertiary = canvas,
        tertiaryContainer = pillWorkoutBg,
        onTertiaryContainer = pillWorkoutFg,
        background = canvas,
        onBackground = mainText,
        surface = raisedPanel,
        onSurface = mainText,
        surfaceVariant = chipBackground,
        onSurfaceVariant = secondaryText,
        surfaceTint = Color.Transparent,
        surfaceContainerLowest = canvas,
        surfaceContainerLow = raisedPanel,
        surfaceContainer = raisedPanel,
        surfaceContainerHigh = chipBackground,
        surfaceContainerHighest = wash,
        surfaceBright = raisedPanel,
        surfaceDim = chipBackground,
        inverseSurface = mainText,
        inverseOnSurface = canvas,
        inversePrimary = if (isDark) KladdeLightColors.accent else KladdeDarkColors.accent,
        outline = boundaryInk,
        outlineVariant = controlOutline,
        error = destructiveInk,
        onError = canvas,
    )

private val lightMaterial = KladdeLightColors.materialScheme()
private val darkMaterial = KladdeDarkColors.materialScheme()

val LocalKladdeColors = staticCompositionLocalOf { KladdeLightColors }
val LocalKladdeTypography = staticCompositionLocalOf { albumType }
val LocalKladdeReducedMotion = staticCompositionLocalOf { false }
val LocalKladdePreferSolidPanels = staticCompositionLocalOf { false }

object KladdeTheme {
    val colors: KladdeColors
        @Composable get() = LocalKladdeColors.current
    val typography: KladdeTypography
        @Composable get() = LocalKladdeTypography.current
    val reducedMotion: Boolean
        @Composable get() = LocalKladdeReducedMotion.current
    val preferSolidPanels: Boolean
        @Composable get() = LocalKladdePreferSolidPanels.current
}

private val privateEditorInfo =
    PlatformTextInputInterceptor { request, next ->
        next.startInputMethod(
            object : PlatformTextInputMethodRequest {
                override fun createInputConnection(outAttributes: EditorInfo) =
                    request.createInputConnection(outAttributes).also {
                        outAttributes.imeOptions = outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    }
            },
        )
    }

@Composable
fun KladdeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    reducedMotion: Boolean = !ValueAnimator.areAnimatorsEnabled(),
    preferSolidPanels: Boolean = false,
    content: @Composable () -> Unit,
) {
    val kladdeColors = if (darkTheme) KladdeDarkColors else KladdeLightColors
    CompositionLocalProvider(
        LocalKladdeColors provides kladdeColors,
        LocalKladdeTypography provides albumType,
        LocalKladdeReducedMotion provides reducedMotion,
        LocalKladdePreferSolidPanels provides preferSolidPanels,
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) darkMaterial else lightMaterial,
            typography = albumMaterialType,
        ) {
            CompositionLocalProvider(LocalContentColor provides kladdeColors.mainText) {
                InterceptPlatformTextInput(privateEditorInfo, content)
            }
        }
    }
}
