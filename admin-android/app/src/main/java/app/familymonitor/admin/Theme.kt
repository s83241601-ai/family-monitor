package app.familymonitor.admin

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val AdminBlue = Color(0xFF1D4ED8)
val AdminBlueDark = Color(0xFF1E3A8A)
val AdminBlueSoft = Color(0xFFDBEAFE)
val AdminCanvas = Color(0xFFF5F7FB)
val AdminInk = Color(0xFF111827)
val AdminMuted = Color(0xFF4B5563)
val AdminOkSoft = Color(0xFFDDF3E6)
val AdminOkInk = Color(0xFF125D3A)
val AdminWarnSoft = Color(0xFFFFF4DB)
val AdminWarnInk = Color(0xFF7A4B00)
val AdminRedSoft = Color(0xFFFEE4E2)
val AdminRedInk = Color(0xFF7A271A)

@Composable
fun FamilyAdminTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = AdminBlue,
            onPrimary = Color.White,
            primaryContainer = AdminBlueSoft,
            onPrimaryContainer = AdminBlueDark,
            background = AdminCanvas,
            onBackground = AdminInk,
            surface = Color.White,
            onSurface = AdminInk,
            surfaceVariant = Color(0xFFEEF2F7),
            onSurfaceVariant = AdminMuted,
            error = Color(0xFFB91C1C),
            errorContainer = AdminRedSoft,
            onErrorContainer = AdminRedInk,
            outline = Color(0xFFCBD5E1),
        ),
        typography = Typography(
            titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 25.sp, lineHeight = 31.sp),
            titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp),
            bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
            bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
            bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
            labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
        ),
        content = content,
    )
}
