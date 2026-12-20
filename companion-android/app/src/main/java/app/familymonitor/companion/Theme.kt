package app.familymonitor.companion

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Brand = Color(0xFF0F6F68)
val BrandDark = Color(0xFF0A3431)
val BrandSoft = Color(0xFFD5ECE9)
val Canvas = Color(0xFFF4F8F7)
val Ink = Color(0xFF152322)
val Muted = Color(0xFF4B5F5C)
val AmberSoft = Color(0xFFFFF4DB)
val AmberInk = Color(0xFF7A4B00)
val RedSoft = Color(0xFFFEE4E2)
val RedInk = Color(0xFF7A271A)
val GreenSoft = Color(0xFFDDF3E6)
val GreenInk = Color(0xFF125D3A)

@Composable
fun FamilyMonitorTheme(content: @Composable () -> Unit) {
    val colors = lightColorScheme(
        primary = Brand,
        onPrimary = Color.White,
        primaryContainer = BrandSoft,
        onPrimaryContainer = BrandDark,
        secondary = Color(0xFF3B6E6A),
        background = Canvas,
        onBackground = Ink,
        surface = Color.White,
        onSurface = Ink,
        surfaceVariant = Color(0xFFE8F0EF),
        onSurfaceVariant = Muted,
        error = Color(0xFFB42318),
        errorContainer = RedSoft,
        onErrorContainer = RedInk,
        outline = Color(0xFFB6C5C2),
    )
    MaterialTheme(
        colorScheme = colors,
        typography = Typography(
            titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 32.sp),
            titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp),
            bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
            bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
            bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
            labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
        ),
        content = content,
    )
}
