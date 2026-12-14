package com.claudeauto.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object C {
    val Night = Color(0xFF070D24)
    val Navy = Color(0xFF0C1840)
    val Card = Color(0xFF111C44)
    val CardHi = Color(0xFF17245A)
    val Claude = Color(0xFFD97757)
    val ClaudeLight = Color(0xFFE99A7E)
    val Snow = Color(0xFFEAF0FF)
    val Muted = Color(0xFF93A3CC)
    val Green = Color(0xFF46C37B)
    val Gold = Color(0xFFFFD166)
    val Red = Color(0xFFE5484D)
}

@Composable
fun ClaudeAutoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = C.Claude, onPrimary = Color.White, secondary = C.ClaudeLight,
            background = C.Night, surface = C.Card, surfaceVariant = C.CardHi, onSurface = C.Snow, onBackground = C.Snow,
            onSurfaceVariant = C.Muted, error = C.Red, surfaceContainer = C.Card, surfaceContainerHigh = C.CardHi,
        ),
        content = content,
    )
}

val nightBrush = Brush.verticalGradient(listOf(Color(0xFF050A1E), Color(0xFF0C1840), Color(0xFF1A2A5E)))

@Composable
fun Card(modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .background(C.Card.copy(alpha = 0.92f), RoundedCornerShape(20.dp))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(20.dp))
            .padding(16.dp),
    ) {
        if (title != null) {
            Text(title.uppercase(), color = C.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
            Spacer(Modifier.padding(top = 8.dp))
        }
        content()
    }
}

@Composable
fun ToggleRow(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = C.Snow, fontSize = 15.sp)
            if (subtitle != null) Text(subtitle, color = C.Muted, fontSize = 12.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange, colors = SwitchDefaults.colors(checkedTrackColor = C.Claude))
    }
}

@Composable
fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, label: String, steps: Int = 0, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = C.Snow, fontSize = 15.sp, modifier = Modifier.weight(1f))
            Text(label, color = C.ClaudeLight, fontSize = 13.sp)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps)
    }
}

@Composable
fun KeyValue(k: String, v: String, color: Color = C.Snow) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(k, color = C.Muted, fontSize = 13.sp, modifier = Modifier.weight(0.42f))
        Text(v, color = color, fontSize = 13.sp, modifier = Modifier.weight(0.58f))
    }
}
