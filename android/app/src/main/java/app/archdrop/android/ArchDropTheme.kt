package app.archdrop.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

private val Night = darkColorScheme(
    primary = Color(0xFFB7A3FF), onPrimary = Color(0xFF19132E),
    primaryContainer = Color(0xFF2E2942), onPrimaryContainer = Color(0xFFD6CAFF),
    secondary = Color(0xFF77DDC6), secondaryContainer = Color(0xFF223638), onSecondaryContainer = Color(0xFF77DDC6),
    surface = Color(0xFF101116), onSurface = Color(0xFFF5F4FB), onSurfaceVariant = Color(0xFFAAAABD),
    surfaceContainerLow = Color(0xFF16171E), surfaceContainer = Color(0xFF1B1C24),
    surfaceContainerHigh = Color(0xFF20212B), surfaceContainerHighest = Color(0xFF252630),
    outline = Color(0xFF777789), outlineVariant = Color(0xFF2E2F3B),
)

private val Day = lightColorScheme(
    primary = Color(0xFF6645C6), onPrimary = Color.White,
    primaryContainer = Color(0xFFE8E1FF), onPrimaryContainer = Color(0xFF4F33A5),
    secondary = Color(0xFF067461), secondaryContainer = Color(0xFFD8F4ED), onSecondaryContainer = Color(0xFF067461),
    surface = Color(0xFFF6F6FB), onSurface = Color(0xFF1A1928), onSurfaceVariant = Color(0xFF5F6072),
    surfaceContainerLow = Color(0xFFF0F0F8), surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFEDEDF5),
    outline = Color(0xFF818094), outlineVariant = Color(0xFFDEDDE9),
)

val ControlShape = RoundedCornerShape(10.dp)
val PanelShape = RoundedCornerShape(16.dp)

@Composable
fun ComponentActivity.ArchDropTheme(dark: Boolean, content: @Composable () -> Unit) {
    SideEffect {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    val type = MaterialTheme.typography
    MaterialTheme(
        colorScheme = if (dark) Night else Day,
        shapes = Shapes(small = ControlShape, medium = RoundedCornerShape(14.dp), large = PanelShape,
            extraLarge = RoundedCornerShape(20.dp)),
        typography = type.copy(
            headlineSmall = type.headlineSmall.copy(fontSize = 23.sp, lineHeight = 29.sp, fontWeight = FontWeight.SemiBold),
            titleLarge = type.titleLarge.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
            titleMedium = type.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            labelLarge = type.labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
            bodyMedium = type.bodyMedium.copy(letterSpacing = 0.sp),
        ),
        content = content,
    )
}

// Small, rounded line icons for the controls shared with the desktop app.
enum class Symbol(path: String) {
    Settings("M10.4 2h3.2l.7 2.3 1.7.7 2.1-1.1 2 2-1.1 2.1.7 1.7 2.3.7v3.2l-2.3.7-.7 1.7 1.1 2.1-2 2-2.1-1.1-1.7.7-.7 2.3h-3.2l-.7-2.3-1.7-.7-2.1 1.1-2-2 1.1-2.1-.7-1.7-2.3-.7v-3.2l2.3-.7.7-1.7-1.1-2.1 2-2L8 5l1.7-.7Z M8.5 12a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0-7 0"),
    Folder("M2 7V5a2 2 0 0 1 2-2h5l3 3h8a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V7Z M2 10h20"),
    Text("M4 7V4h16v3M12 4v16M8 20h8"),
    Refresh("M20 4v6h-6M20 10a8.4 8.4 0 1 0-.6 6"),
    Desktop("M4 3h16q2 0 2 2v10q0 2-2 2H4q-2 0-2-2V5q0-2 2-2Z M12 17v4M8 21h8"),
    Mobile("M8 2h8q2 0 2 2v16q0 2-2 2H8q-2 0-2-2V4q0-2 2-2Z M11 19h2"),
    Send("M3 3l19 9-19 9 3-9-3-9Z M6 12h16"),
    Wifi("M2 8Q12-1 22 8 M5 12Q12 5.5 19 12 M8.5 15.5Q12 12 15.5 15.5 M12 19h.01"),
    Shield("M12 2Q16 5 21 5v6q0 7-9 11-9-4-9-11V5Q8 5 12 2Z M8 12l3 3 5-6"),
    Lock("M5 10h14v11H5Z M8 10V7a4 4 0 1 1 8 0v3 M12 14v3"),
    Back("M20 12H4m7-7-7 7 7 7"),
    Close("M6 6l12 12M6 18 18 6"),
    Theme("M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20M12 2v20 M16 6v12 M19 9v6");

    val image by lazy {
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = 1.85f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
            .build()
    }
}

@Composable
fun Glyph(symbol: Symbol, label: String? = null, size: Dp = 20.dp, tint: Color = LocalContentColor.current) {
    Icon(symbol.image, label, Modifier.size(size), tint)
}

@Composable
fun Panel(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = PanelShape, color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}
