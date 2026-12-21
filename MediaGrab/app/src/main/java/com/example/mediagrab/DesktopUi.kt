package com.example.mediagrab

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

fun desktopWidthLabel(w: Int): String = if (w > 0) "$w px" else "otomatis"

/** Kontrol zoom melayang untuk mode desktop: perkecil, persen, perbesar, atur ulang. */
@Composable
fun ZoomPill(state: BrowserState, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton({ state.zoomOut() }, Modifier.size(34.dp)) {
                Icon(Icons.Default.Remove, "Perkecil", Modifier.size(18.dp))
            }
            Text(
                "${state.zoomPercent}%", fontSize = 12.sp, textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 38.dp)
            )
            IconButton({ state.zoomIn() }, Modifier.size(34.dp)) {
                Icon(Icons.Default.Add, "Perbesar", Modifier.size(18.dp))
            }
            IconButton({ state.resetZoom() }, Modifier.size(34.dp)) {
                Icon(Icons.Default.FitScreen, "Atur ulang zoom", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.secondary)
            }
        }
    }
}

/** Bilah info tipis di bawah browser saat mode desktop aktif. */
@Composable
fun DesktopStatus(state: BrowserState) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("PC Mode", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.secondary)
        Text(
            " • ${desktopWidthLabel(state.prefs.desktopWidth)} • ${state.zoomPercent}%",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
