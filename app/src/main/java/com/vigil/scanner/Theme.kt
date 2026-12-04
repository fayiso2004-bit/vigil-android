package com.vigil.scanner

import android.graphics.Typeface
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** "Stone and signal" tokens from the design brief. Defined once, here. */
object C {
    val s950 = Color(0xFF141516); val s900 = Color(0xFF1C1D1F); val s700 = Color(0xFF3A3C3F)
    val s400 = Color(0xFF8E9094); val s100 = Color(0xFFE9E8E5); val s50 = Color(0xFFF6F5F3)
    val ink = Color(0xFF0E0F10)
    val allow = Color(0xFF1FBF6B); val reject = Color(0xFFE5484D); val caution = Color(0xFFE8A317)
}

/** One palette per surface. The scan screen is always dark. Admin follows the phone's light or dark setting. */
class Pal(val bg: Color, val card: Color, val text: Color, val sub: Color, val line: Color)
val DarkPal = Pal(C.s950, C.s900, C.s100, C.s400, C.s700)
val LightPal = Pal(C.s100, C.s50, C.ink, C.ink.copy(alpha = 0.72f), C.ink.copy(alpha = 0.22f))
val LocalPal = staticCompositionLocalOf { DarkPal }

@Composable
fun palNow(): Pal = if (isSystemInDarkTheme()) DarkPal else LightPal

val Heavy = FontFamily(Typeface.create("sans-serif-condensed", Typeface.BOLD))
val Body = FontFamily.SansSerif
val Mono = FontFamily.Monospace

private val Sq = RoundedCornerShape(4.dp)

@Composable
fun T(
    text: String, size: TextUnit = 16.sp, color: Color = C.s100, family: FontFamily = Body,
    modifier: Modifier = Modifier, align: TextAlign = TextAlign.Start, spacing: TextUnit = 0.sp,
    tnum: Boolean = false,
) = BasicText(
    text, modifier,
    style = TextStyle(color = color, fontSize = size, fontFamily = family, textAlign = align,
        letterSpacing = spacing, fontFeatureSettings = if (tnum) "tnum" else null),
)

/** Small all-caps label. */
@Composable
fun Lbl(text: String, modifier: Modifier = Modifier) {
    T(text.uppercase(), 12.sp, LocalPal.current.sub, Body, modifier, spacing = 1.sp)
}

/** Plain explanation line. */
@Composable
fun Note(text: String, modifier: Modifier = Modifier) {
    T(text, 15.sp, LocalPal.current.sub, Body, modifier)
}

@Composable
fun Btn(label: String, filled: Boolean = false, enabled: Boolean = true, desc: String? = null, onClick: () -> Unit) {
    val p = LocalPal.current
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val bg = if (pressed) (if (filled) p.sub else p.line) else (if (filled) p.text else Color.Transparent)
    val fg = if (filled) p.bg else p.text
    val a = if (enabled) 1f else 0.4f
    Box(
        Modifier.fillMaxWidth().height(56.dp)
            .background(bg, Sq).border(1.5.dp, p.text.copy(alpha = a), Sq)
            .clickable(interactionSource = src, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { if (desc != null) contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) { T(label, 17.sp, fg.copy(alpha = a), Heavy, spacing = 2.sp) }
}

/** 48 dp square button with a short label, for steppers. */
@Composable
fun SmallBtn(label: String, desc: String, enabled: Boolean = true, onClick: () -> Unit) {
    val p = LocalPal.current
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    Box(
        Modifier.size(48.dp).background(if (pressed) p.line else Color.Transparent, Sq)
            .border(1.5.dp, p.text.copy(alpha = if (enabled) 1f else 0.35f), Sq)
            .clickable(interactionSource = src, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center,
    ) { T(label, 22.sp, p.text.copy(alpha = if (enabled) 1f else 0.4f), Heavy) }
}

@Composable
fun IconBtn(desc: String, onClick: () -> Unit, glyph: @Composable BoxScope.() -> Unit) {
    Box(
        Modifier.size(48.dp)
            .clickable(onClickLabel = desc, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = desc },
        contentAlignment = Alignment.Center,
        content = glyph,
    )
}

@Composable
fun BackGlyph(c: Color) {
    Canvas(Modifier.size(24.dp)) {
        val w = 2.dp.toPx(); val s = size
        drawLine(c, Offset(s.width * 0.85f, s.height * 0.5f), Offset(s.width * 0.15f, s.height * 0.5f), w, StrokeCap.Square)
        drawLine(c, Offset(s.width * 0.15f, s.height * 0.5f), Offset(s.width * 0.45f, s.height * 0.2f), w, StrokeCap.Square)
        drawLine(c, Offset(s.width * 0.15f, s.height * 0.5f), Offset(s.width * 0.45f, s.height * 0.8f), w, StrokeCap.Square)
    }
}

@Composable
fun MenuGlyph(c: Color) {
    Canvas(Modifier.size(24.dp)) {
        val w = 2.dp.toPx(); val s = size
        for (f in listOf(0.25f, 0.5f, 0.75f))
            drawLine(c, Offset(s.width * 0.1f, s.height * f), Offset(s.width * 0.9f, s.height * f), w, StrokeCap.Square)
    }
}

/** Admin-style page: header with back button, scrolling content. Light or dark by the phone's setting. */
@Composable
fun Page(title: String, onBack: (() -> Unit)?, scroll: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val pal = palNow()
    CompositionLocalProvider(LocalPal provides pal) {
        Column(Modifier.fillMaxSize().background(pal.bg).systemBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) IconBtn("Back", onBack) { BackGlyph(pal.text) }
                T(title.uppercase(), 30.sp, pal.text, Heavy,
                    Modifier.padding(start = if (onBack == null) 12.dp else 4.dp).semantics { heading() }, spacing = 1.sp)
            }
            Column(
                Modifier.weight(1f).fillMaxWidth()
                    .then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                    .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                content = content,
            )
        }
    }
}

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPal.current
    Column(modifier.fillMaxWidth().background(p.card, Sq).border(1.dp, p.line, Sq).padding(16.dp), content = content)
}

@Composable
fun Gap(h: Int = 12) { Spacer(Modifier.height(h.dp)) }

/** Status square: green or red only ever means a result or a status. */
@Composable
fun Dot(c: Color) { Box(Modifier.size(10.dp).background(c)) }

@Composable
fun Seg(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val p = LocalPal.current
    Row(Modifier.fillMaxWidth().border(1.5.dp, p.text, Sq)) {
        options.forEachIndexed { i, o ->
            val on = i == selected
            Box(
                Modifier.weight(1f).height(48.dp).background(if (on) p.text else Color.Transparent)
                    .clickable(role = Role.RadioButton, onClickLabel = o, onClick = { onSelect(i) })
                    .semantics { contentDescription = o + if (on) ", selected" else "" },
                contentAlignment = Alignment.Center,
            ) { T(o.uppercase(), 15.sp, if (on) p.bg else p.text, Heavy, spacing = 1.sp) }
        }
    }
}

@Composable
fun Field(
    value: String, onChange: (String) -> Unit, label: String, hint: String = "",
    keyboard: KeyboardType = KeyboardType.Text, mono: Boolean = false,
) {
    val p = LocalPal.current
    Lbl(label)
    Gap(6)
    Box(Modifier.fillMaxWidth().height(56.dp).border(1.5.dp, p.line, Sq).padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
        BasicTextField(
            value, onChange, singleLine = true, cursorBrush = SolidColor(p.text),
            textStyle = TextStyle(color = p.text, fontSize = 17.sp, fontFamily = if (mono) Mono else Body),
            keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty() && hint.isNotEmpty()) T(hint, 17.sp, p.sub, if (mono) Mono else Body)
                    inner()
                }
            },
        )
    }
}

/** Replaces the system dialog. Back and a tap outside both mean "no". */
@Composable
fun Confirm(title: String, body: String, yes: String, onYes: () -> Unit, onNo: () -> Unit) {
    val pal = palNow()
    BackHandler(onBack = onNo)
    CompositionLocalProvider(LocalPal provides pal) {
        Box(
            Modifier.fillMaxSize().background(Color(0xCC000000))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onNo),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.padding(24.dp).fillMaxWidth().background(pal.card, Sq).border(1.dp, pal.line, Sq)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
                    .padding(20.dp)
                    .semantics { liveRegion = LiveRegionMode.Assertive },
            ) {
                T(title.uppercase(), 26.sp, pal.text, Heavy, spacing = 1.sp)
                Gap(8)
                T(body, 16.sp, pal.sub)
                Gap(20)
                Btn(yes, filled = true, onClick = onYes)
                Gap(10)
                Btn("CANCEL", onClick = onNo)
            }
        }
    }
}
