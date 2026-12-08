package com.example.taskmanager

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Draws a rolling CPU usage curve using 0..100 percentage samples.
 * The newest sample is drawn on the right.
 */
@Composable
fun CpuCurveChart(
    history: List<Int>,
    currentPercent: Int,
    modifier: Modifier = Modifier
) {
    Card(modifier = modifier) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text("CPU使用率曲线", style = MaterialTheme.typography.labelMedium)
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "$currentPercent%",
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Canvas(modifier = Modifier.fillMaxWidth().height(96.dp)) {
                val chartWidth = size.width
                val chartHeight = size.height

                val gridColor = Color(0xFFCBD5E1)
                val lineColor = Color(0xFF2563EB)

                for (step in 0..4) {
                    val y = chartHeight * step / 4f
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, y),
                        end = Offset(chartWidth, y),
                        strokeWidth = 1.dp.toPx()
                    )
                }

                val samples = history.map { it.coerceIn(0, 100) }
                if (samples.isNotEmpty()) {
                    val stepX = if (samples.size <= 1) {
                        0f
                    } else {
                        chartWidth / (samples.size - 1).toFloat()
                    }

                    val linePath = Path()
                    val areaPath = Path()

                    samples.forEachIndexed { index, value ->
                        val x = index * stepX
                        val y = chartHeight - (value / 100f * chartHeight)
                        if (index == 0) {
                            linePath.moveTo(x, y)
                            areaPath.moveTo(x, chartHeight)
                            areaPath.lineTo(x, y)
                        } else {
                            linePath.lineTo(x, y)
                            areaPath.lineTo(x, y)
                        }
                    }

                    val lastX = (samples.size - 1) * stepX
                    areaPath.lineTo(lastX, chartHeight)
                    areaPath.close()

                    drawPath(
                        path = areaPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color(0x662563EB),
                                Color(0x002563EB)
                            )
                        )
                    )
                    drawPath(
                        path = linePath,
                        color = lineColor,
                        style = Stroke(width = 2.dp.toPx())
                    )

                    val lastY = chartHeight - (samples.last() / 100f * chartHeight)
                    drawCircle(
                        color = lineColor,
                        radius = 4.dp.toPx(),
                        center = Offset(lastX, lastY)
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "最近 ${history.size} 次采样 · 0% — 100%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
