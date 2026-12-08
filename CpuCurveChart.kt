package com.example.taskmanager

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * A rolling CPU usage chart. The newest sample is displayed on the right.
 * Supply values in the range 0..100 from [SystemStats.cpuHistory].
 */
@Composable
fun CpuCurveChart(
    history: List<Int>,
    currentPercent: Int,
    modifier: Modifier = Modifier
) {
    val progress = remember { Animatable(0f) }

    LaunchedEffect(history) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(durationMillis = 240))
    }

    Card(modifier = modifier) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(Modifier.fillMaxWidth()) {
                Text(
                    text = "CPU",
                    style = MaterialTheme.typography.labelMedium
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "$currentPercent%",
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium
                )
            }

            Spacer(Modifier.height(8.dp))

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(96.dp)
            ) {
                val width = size.width
                val height = size.height
                val samples = history.map { it.coerceIn(0, 100) }

                val gridColor = androidx.compose.ui.graphics.Color(0xFFCBD5E1)
                val lineColor = androidx.compose.ui.graphics.Color(0xFF2563EB)

                for (step in 0..4) {
                    val y = height * step / 4f
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, y),
                        end = Offset(width, y),
                        strokeWidth = 1.dp.toPx()
                    )
                }

                if (samples.isNotEmpty()) {
                    val stepX = if (samples.size <= 1) 0f else width / (samples.size - 1).toFloat()
                    val linePath = Path()
                    val areaPath = Path()
                    val bottom = height

                    samples.forEachIndexed { index, value ->
                        val x = (index * stepX * progress.value)
                        val y = height - (value / 100f * height)
                        if (index == 0) {
                            linePath.moveTo(x, y)
                            areaPath.moveTo(x, bottom)
                            areaPath.lineTo(x, y)
                        } else {
                            linePath.lineTo(x, y)
                            areaPath.lineTo(x, y)
                        }
                    }

                    val lastX = ((samples.size - 1) * stepX * progress.value)
                    areaPath.lineTo(lastX, bottom)
                    areaPath.close()

                    drawPath(
                        path = areaPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                androidx.compose.ui.graphics.Color(0x662563EB),
                                androidx.compose.ui.graphics.Color(0x002563EB)
                            )
                        )
                    )
                    drawPath(
                        path = linePath,
                        color = lineColor,
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
            }

            Text(
                text = "0 — 100%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
