package com.speedtester.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale

/** Separate live and completed phase readings; never mistake a missing rate for zero. */
internal object SpeedRatePresentation {
    fun shown(testing: Boolean, completedPhase: Double?, liveMbps: Float, previous: Double?): Double? {
        val candidate = if (testing) completedPhase ?: liveMbps.takeIf { it > 0f }?.toDouble() else previous
        return candidate?.takeIf { it.isFinite() && it >= 0.0 }
    }

    fun format(mbps: Double?): String =
        if (mbps == null || !mbps.isFinite() || mbps < 0.0) "—"
        else String.format(Locale.US, "%.1f", mbps)
}

private val downloadTint = Color(0xFF8CBAC4)
private val uploadTint = Color(0xFFB3A0D1)

@Composable
private fun RateCard(
    label: String, value: Double?, icon: ImageVector, tint: Color, modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val light = scheme.surface.luminance() > 0.5f
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, if (light) tint.copy(alpha = 0.25f) else scheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = if (light) tint.copy(alpha = 0.07f) else scheme.surfaceContainerHigh)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(23.dp))
                Spacer(Modifier.width(7.dp))
                Text(label, style = MaterialTheme.typography.labelLarge,
                    color = if (light) tint else scheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
            }
            Text(SpeedRatePresentation.format(value),
                style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface)
            Text("Mbps", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun SpeedRateCards(download: Double?, upload: Double?, modifier: Modifier = Modifier) {
    val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val downColor = if (light) Color(0xFF006874) else downloadTint
    val upColor = if (light) Color(0xFF5B3BA6) else uploadTint
    BoxWithConstraints(modifier.fillMaxWidth()) {
        if (useSingleDashboardColumn(maxWidth.value, LocalDensity.current.fontScale)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RateCard("Download", download, Icons.Default.ArrowDownward, downColor, Modifier.fillMaxWidth())
                RateCard("Upload", upload, Icons.Default.ArrowUpward, upColor, Modifier.fillMaxWidth())
            }
        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RateCard("Download", download, Icons.Default.ArrowDownward, downColor, Modifier.weight(1f))
            RateCard("Upload", upload, Icons.Default.ArrowUpward, upColor, Modifier.weight(1f))
        }
    }
}
