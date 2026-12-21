package com.example.mediagrab

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Efek kecil bersama untuk kedua tema (Emas / Biru malam). Semua berbasis warna tema. */

@Composable
fun accentBrush(): Brush {
    val c = MaterialTheme.colorScheme
    return Brush.horizontalGradient(listOf(c.secondary, c.primary))
}

/** Cahaya lembut warna aksen di sekeliling komponen. */
@Composable
fun Modifier.glow(shape: Shape, radius: Dp = 10.dp, alpha: Float = 0.35f): Modifier {
    val a = MaterialTheme.colorScheme.primary.copy(alpha = alpha)
    return this.shadow(radius, shape, ambientColor = a, spotColor = a)
}

/** Latar gradien tipis untuk toolbar / judul jendela. */
@Composable
fun Modifier.barGradient(): Modifier {
    val c = MaterialTheme.colorScheme
    return this.background(Brush.verticalGradient(listOf(c.surfaceVariant, c.surface)))
}

/** Baris yang ditekan / aktif: gradien aksen tipis dari kiri. */
@Composable
fun Modifier.accentRowTint(active: Boolean): Modifier {
    if (!active) return this
    val p = MaterialTheme.colorScheme.primary
    return this.background(Brush.horizontalGradient(listOf(p.copy(alpha = 0.16f), Color.Transparent)))
}

/** Garis pemisah yang memudar di kedua ujung. */
@Composable
fun FadeDivider(modifier: Modifier = Modifier) {
    val o = MaterialTheme.colorScheme.outline
    Box(
        modifier.fillMaxWidth().height(1.dp)
            .background(Brush.horizontalGradient(listOf(Color.Transparent, o, o, Color.Transparent)))
    )
}

/** Tombol bergradien aksen dengan cahaya; mengecil sedikit saat ditekan. */
@Composable
fun GlowButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val sc by androidx.compose.animation.core.animateFloatAsState(if (pressed) 0.95f else 1f, label = "press")
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier
            .scale(sc)
            .glow(shape, 8.dp, 0.3f)
            .clip(shape)
            .background(accentBrush())
            .clickable(interactionSource = src, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = MaterialTheme.colorScheme.onPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Bar progres: gradien aksen + garis diagonal yang bergerak + titik bercahaya di ujung. */
@Composable
fun StripedProgress(progress: Float, modifier: Modifier = Modifier, height: Dp = 4.dp, animate: Boolean = true) {
    val c = MaterialTheme.colorScheme
    val shift = if (animate) {
        val t = rememberInfiniteTransition(label = "stripe")
        val v by t.animateFloat(0f, 16f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "s")
        v
    } else 0f
    Canvas(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(height))) {
        val h = size.height
        drawRoundRect(c.surfaceVariant, size = size, cornerRadius = CornerRadius(h, h))
        val w = size.width * progress.coerceIn(0f, 1f)
        if (w > 0f) {
            drawRoundRect(
                Brush.horizontalGradient(listOf(c.primary, c.secondary), 0f, w.coerceAtLeast(1f)),
                size = Size(w, h), cornerRadius = CornerRadius(h, h)
            )
            var x = -16f + shift
            while (x < w) {
                drawLine(
                    Color.Black.copy(alpha = 0.16f),
                    Offset(x, h), Offset(x + h, 0f), strokeWidth = 3f
                )
                x += 16f
            }
            drawCircle(c.secondary.copy(alpha = 0.55f), radius = h * 1.1f, center = Offset(w, h / 2))
            drawCircle(c.secondary, radius = h * 0.55f, center = Offset(w, h / 2))
        }
    }
}
