package com.codezyu.dayplan

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

private val light =
    lightColorScheme(
        primary = Color(0xFF4856CF),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFE9EDFF),
        onPrimaryContainer = Color(0xFF3B49BF),
        background = Color(0xFFF5F6FC),
        surface = Color.White,
        secondaryContainer = Color(0xFFE8ECFF),
        onSecondaryContainer = Color(0xFF3E48A9),
        onSurface = Color(0xFF1B223D),
        onBackground = Color(0xFF1B223D),
        onSurfaceVariant = Color(0xFF616B84),
        surfaceVariant = Color(0xFFE9ECF6),
        outlineVariant = Color(0xFFE1E5F0),
        outline = Color(0xFF78819A),
    )
private val dark =
    darkColorScheme(
        primary = Color(0xFFB7C0FF),
        onPrimary = Color(0xFF202D7E),
        primaryContainer = Color(0xFF303B79),
        onPrimaryContainer = Color(0xFFE4E7FF),
        secondaryContainer = Color(0xFF32385F),
        onSecondaryContainer = Color(0xFFDEE0FF),
        background = Color(0xFF101324),
        surface = Color(0xFF1B2036),
        onBackground = Color(0xFFEEF0FF),
        onSurface = Color(0xFFEEF0FF),
        onSurfaceVariant = Color(0xFFAEB8D2),
        surfaceVariant = Color(0xFF252C47),
        outlineVariant = Color(0xFF2D3550),
    )
val palette: ColorScheme
    @Composable get() = MaterialTheme.colorScheme

@Composable
fun DayTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light, content = content)
}

fun Kind.icon() =
    when (this) {
        Kind.WORK,
        Kind.EXTRA -> DayIcons.WorkOutline
        Kind.NAP,
        Kind.SLEEP -> DayIcons.Bedtime
        Kind.START -> DayIcons.WbSunny
        Kind.BREAKFAST -> DayIcons.BakeryDining
        Kind.LUNCH,
        Kind.DINNER -> DayIcons.Restaurant
        Kind.PAUSE -> DayIcons.Coffee
        Kind.GO,
        Kind.HOME -> DayIcons.Commute
        Kind.MOVE -> DayIcons.DirectionsWalk
        Kind.INBOX -> DayIcons.Forum
        Kind.GOAL -> DayIcons.BookmarkBorder
        Kind.EVENT -> DayIcons.Event
        Kind.WIND -> DayIcons.NightsStay
        Kind.FREE,
        Kind.QUIET -> DayIcons.Spa
    }

@Composable
fun Logo() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp).clip(RoundedCornerShape(25))) {
            Image(painterResource(R.drawable.mark_background), null, Modifier.fillMaxSize())
            Image(
                painterResource(R.drawable.mark),
                null,
                Modifier.fillMaxSize().padding(top = 2.67.dp),
                alignment = Alignment.BottomCenter,
            )
        }
        Spacer(Modifier.width(9.dp))
        Text("日序", fontSize = 21.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
    }
}

@Composable
fun SectionTitle(text: String, end: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).heightIn(min = 32.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.Bold)
        end()
    }
}

@Composable
fun Label(text: String, modifier: Modifier = Modifier, color: Color = palette.onSurfaceVariant) {
    Text(text, modifier, fontSize = 13.sp, lineHeight = 20.sp, color = color)
}

@Composable
fun Tile(modifier: Modifier = Modifier, body: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(palette.surface)
            .border(1.dp, palette.outlineVariant.copy(.6f), RoundedCornerShape(20.dp))
            .padding(vertical = 4.dp),
        content = body,
    )
}

@Composable
fun Glyph(icon: ImageVector, size: Int = 38) {
    Box(
        Modifier.size(size.dp).background(palette.primaryContainer, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size((size * 0.56f).dp), tint = palette.onPrimaryContainer)
    }
}

@Composable
fun Item(
    title: String,
    sub: String = "",
    icon: ImageVector? = null,
    end: String = "",
    onClick: (() -> Unit)? = null,
    content: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .heightIn(min = 54.dp)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) Glyph(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 23.sp)
            if (sub.isNotEmpty()) Label(sub)
        }
        if (end.isNotEmpty())
            Text(end, fontSize = 15.sp, color = palette.primary, fontWeight = FontWeight.Medium)
        if (content != null) content()
        else if (onClick != null)
            Icon(DayIcons.ChevronRight, null, Modifier.size(19.dp), tint = palette.onSurfaceVariant)
    }
}

@Composable
fun RowSwitch(title: String, value: Boolean, sub: String = "", change: (Boolean) -> Unit) {
    Item(title, sub, onClick = { change(!value) }) { Switch(value, onCheckedChange = change) }
}

@Composable
fun WideButton(title: String, enabled: Boolean = true, action: () -> Unit) {
    Button(
        onClick = action,
        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
        shape = RoundedCornerShape(16.dp),
        enabled = enabled,
    ) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    }
}

@Composable
fun Segments(items: List<String>, index: Int, change: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(palette.surfaceVariant, RoundedCornerShape(16.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        items.forEachIndexed { i, label ->
            val active = i == index
            Box(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (active) palette.surface else Color.Transparent)
                    .semantics { selected = active }
                    .clickable { change(i) }
                    .heightIn(min = 40.dp)
                    .padding(horizontal = 2.dp, vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    fontSize = 14.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    color = if (active) palette.primary else palette.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun PanelPage(
    title: String,
    vm: Assistant,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 6.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = vm::closePanel) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回")
            }
            Text(title, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        }
        Column(
            Modifier.weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
        if (vm.error != null || footer != null) {
            Column(
                Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                vm.error?.let { Label(it, color = palette.error) }
                if (footer != null) footer()
            }
        }
    }
}

@Composable
fun Kind.accent(): Color {
    val night = isSystemInDarkTheme()
    return when (this) {
        Kind.PAUSE,
        Kind.BREAKFAST,
        Kind.LUNCH,
        Kind.DINNER -> if (night) Color(0xFFFFBE85) else Color(0xFFAF591D)
        Kind.SLEEP,
        Kind.WIND,
        Kind.NAP -> if (night) Color(0xFFCFB6FF) else Color(0xFF8054BE)
        Kind.INBOX,
        Kind.EVENT -> if (night) Color(0xFFEFB6CE) else Color(0xFFAA466D)
        Kind.MOVE,
        Kind.FREE,
        Kind.GO,
        Kind.HOME -> if (night) Color(0xFF99CCFF) else Color(0xFF2E68AB)
        else -> palette.primary
    }
}

@Composable
fun KindGlyph(kind: Kind) {
    val accent = kind.accent()
    Box(
        Modifier.size(43.dp).background(accent.copy(alpha = .115f), RoundedCornerShape(15.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(kind.icon(), null, Modifier.size(23.dp), tint = accent)
    }
}
