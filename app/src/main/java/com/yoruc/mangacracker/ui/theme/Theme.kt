package com.yoruc.mangacracker.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** One look of the app (Settings > Display > Look): all dark, the accent and the second colour change the mood. */
class Look(
    val id: String, val name: String,
    val bg: Long, val card: Long, val card2: Long, val line: Long,
    val accent: Long, val accentSoft: Long, val second: Long,
    val text: Long, val text2: Long, val text3: Long, val text3Bright: Long,
)

// The colours every screen draws with. They follow the picked look (the names Blue / Pink are from the first look:
// Blue = the look's accent, Pink = its second colour).
object Mc {
    val looks = listOf(
        // night sky violet with cherry-blossom pink and lilac
        Look("sakura", "Sakura Night", 0xFF0E0A17, 0xFF191325, 0xFF231A34, 0xFF32254A,
            0xFFFF6FA8, 0xFF8A3A60, 0xFFB79CFF, 0xFFF5EFFB, 0xFFB5A8CB, 0xFF7B6E93, 0xFFA194B8),
        // black-blue with neon cyan and hot pink signs
        Look("akiba", "Neon Akiba", 0xFF070912, 0xFF0F1326, 0xFF171D38, 0xFF252E55,
            0xFF2BE4FF, 0xFF1A7F93, 0xFFFF4FA3, 0xFFEEF3FF, 0xFFA3AECB, 0xFF68759A, 0xFF8E9BC0),
        // deep purple with lilac and peach
        Look("amethyst", "Amethyst", 0xFF0D0A1A, 0xFF17122B, 0xFF201A3B, 0xFF2F2752,
            0xFFB58BFF, 0xFF5F479A, 0xFFFF9FB5, 0xFFF1EDFB, 0xFFADA4C8, 0xFF746B92, 0xFF9A91B8),
        // the first look: AniList's dark navy
        Look("navy", "AniList Navy", 0xFF0B1622, 0xFF151F2E, 0xFF1C2838, 0xFF243246,
            0xFF3DB4F2, 0xFF2B6E94, 0xFFFF5C8A, 0xFFEDF1F5, 0xFF9FADBD, 0xFF6B7C8F, 0xFF93A4B7),
    )
    var look by mutableStateOf(looks[0])
    fun byId(id: String) = looks.firstOrNull { it.id == id } ?: looks[0]

    val Bg: Color get() = Color(look.bg)
    val Card: Color get() = Color(look.card)
    val Card2: Color get() = Color(look.card2)
    val Line: Color get() = Color(look.line)
    val Blue: Color get() = Color(look.accent)
    val BlueSoft: Color get() = Color(look.accentSoft)
    val Pink: Color get() = Color(look.second)
    val Green = Color(0xFF7BD555)
    val Orange = Color(0xFFF79A63)
    val Text: Color get() = Color(look.text)
    val Text2: Color get() = Color(look.text2)
    /** Settings > Display > Brighter small text */
    var bright by mutableStateOf(false)
    val Text3: Color get() = Color(if (bright) look.text3Bright else look.text3)

    /** The look's two colours side by side: picked chips, the bar before a section title, big buttons. */
    val Glow: Brush get() = Brush.horizontalGradient(listOf(Color(look.accent), Color(look.second)))
    /** A faint wash of the two colours over the card colour, for big quiet surfaces (the tab bar). */
    val Wash: Brush get() = Brush.linearGradient(listOf(
        Color(look.accent).copy(alpha = 0.16f), Color.Transparent, Color(look.second).copy(alpha = 0.12f)))

    /** Pastel pill colour for a genre name (stable per name), like AniList's genre tags. */
    fun genreColor(name: String): Color {
        val hues = listOf(0xFF3DB4F2, 0xFFC063FF, 0xFFFF5C8A, 0xFFF79A63, 0xFF7BD555, 0xFF4CCFC4, 0xFFE8B649, 0xFF8C9EFF)
        return Color(hues[(name.lowercase().hashCode() and 0x7fffffff) % hues.size])
    }
}

private fun scheme(l: Look) = darkColorScheme(
    primary = Color(l.accent),
    onPrimary = Color(0xFF0A0710),
    primaryContainer = Color(l.accentSoft),
    onPrimaryContainer = Color(l.text),
    secondary = Color(l.second),
    onSecondary = Color(0xFF0A0710),
    secondaryContainer = Color(l.card2),
    onSecondaryContainer = Color(l.text),
    tertiary = Mc.Green,
    background = Color(l.bg),
    onBackground = Color(l.text),
    surface = Color(l.bg),
    onSurface = Color(l.text),
    surfaceVariant = Color(l.card),
    onSurfaceVariant = Color(l.text2),
    surfaceContainer = Color(l.card),
    surfaceContainerLow = Color(l.card),
    surfaceContainerHigh = Color(l.card2),
    surfaceContainerHighest = Color(l.card2),
    surfaceContainerLowest = Color(l.bg),
    outline = Color(l.line),
    outlineVariant = Color(l.line),
    error = Color(0xFFFF6B6B),
)

private val type = Typography(
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
)

@Composable
fun MangaCrackerTheme(content: @Composable () -> Unit) {
    val s by com.yoruc.mangacracker.core.Repo.settings.collectAsState()
    // set while composing (not after it): the very first frame is already drawn in the picked look
    val look = Mc.byId(s.look)
    if (Mc.look !== look) Mc.look = look
    androidx.compose.runtime.SideEffect { Mc.bright = s.brightText }
    val colors = remember(look) { scheme(look) }
    val d = androidx.compose.ui.platform.LocalDensity.current
    val scale = s.uiScale.coerceIn(0.85f, 1.5f)
    // Settings > Display > Interface size: the whole window drawn bigger (text, covers, buttons alike)
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density * scale, d.fontScale),
    ) { MaterialTheme(colorScheme = colors, typography = type, content = content) }
}
