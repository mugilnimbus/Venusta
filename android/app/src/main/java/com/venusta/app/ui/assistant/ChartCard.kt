package com.venusta.app.ui.assistant

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.venusta.app.assistant.AssistantChart
import com.venusta.app.assistant.ChartType
import com.venusta.app.ui.DonutChart
import com.venusta.app.ui.LegendDot
import com.venusta.app.ui.glass
import com.venusta.app.ui.reportChartColors
import com.venusta.app.ui.savePictureToGallery
import com.venusta.app.ui.theme.ExpenseRed
import com.venusta.app.ui.theme.VenustaVisuals
import kotlinx.coroutines.launch

/** A chart in the chat, and the button that saves its picture. The button is not part of the picture. */
@Composable
internal fun ChartCard(chart: AssistantChart) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val picture = rememberGraphicsLayer()
    var saving by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(20.dp))) {
        ChartPicture(chart, Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).drawWithContent {
            picture.record { this@drawWithContent.drawContent() }
            drawLayer(picture)
        })
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(result.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = VenustaVisuals.accents.muted)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) TextButton(enabled = !saving, onClick = {
                saving = true
                scope.launch {
                    result = savePictureToGallery(context, picture.toImageBitmap().asAndroidBitmap(), chart.title)
                        .fold({ "Saved in Pictures/Venusta" }, { "Not saved: ${it.message}" })
                    saving = false
                }
            }) {
                Icon(Icons.Default.Download, null, Modifier.size(18.dp))
                Text("  Save to gallery")
            }
        }
    }
}

/** The title and the chart on a solid background, so the saved picture is readable everywhere. */
@Composable
private fun ChartPicture(chart: AssistantChart, modifier: Modifier) {
    Column(modifier.background(VenustaVisuals.accents.background).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(chart.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        if (chart.subtitle.isNotEmpty()) Text(chart.subtitle, style = MaterialTheme.typography.bodySmall, color = VenustaVisuals.accents.muted)
        when (chart.type) {
            ChartType.BAR -> Bars(chart)
            ChartType.LINE -> Line(chart)
            ChartType.PIE -> Pie(chart)
        }
    }
}

/** One row for each value, because long category names do not fit under upright bars on a phone. */
@Composable
private fun Bars(chart: AssistantChart) {
    val largest = chart.points.maxOf { kotlin.math.abs(it.valueMinor) }.coerceAtLeast(1L)
    chart.points.forEach { point ->
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            LabelAndValue(point.label, chart.shown(point.valueMinor))
            val share = kotlin.math.abs(point.valueMinor).toFloat() / largest
            val color = if (point.valueMinor < 0) ExpenseRed else MaterialTheme.colorScheme.primary
            Box(Modifier.fillMaxWidth(share).height(10.dp).background(color, RoundedCornerShape(5.dp)))
        }
    }
}

@Composable
private fun Pie(chart: AssistantChart) {
    val colors = reportChartColors()
    val total = chart.points.sumOf { it.valueMinor }
    Box(Modifier.fillMaxWidth().padding(vertical = 14.dp), contentAlignment = Alignment.Center) {
        DonutChart(chart.points.map { it.valueMinor }, chart.shown(total), colors, Modifier.size(170.dp), "total")
    }
    chart.points.forEachIndexed { index, point ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            LegendDot(colors[index % colors.size], point.label)
            Spacer(Modifier.weight(1f))
            Text("${chart.shown(point.valueMinor)} · ${(point.valueMinor * 100 + total / 2) / total}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** The line starts at zero, so a small change does not look like a large one. */
@Composable
private fun Line(chart: AssistantChart) {
    val lineColor = MaterialTheme.colorScheme.primary
    val gridColor = VenustaVisuals.accents.muted.copy(alpha = .3f)
    val textStyle = MaterialTheme.typography.labelSmall.copy(color = VenustaVisuals.accents.muted)
    val measurer = rememberTextMeasurer()
    val values = chart.points.map { it.valueMinor }
    val top = maxOf(values.max(), 0L)
    val bottom = minOf(values.min(), 0L)
    val description = chart.points.joinToString { "${it.label} ${chart.shown(it.valueMinor)}" }
    Canvas(Modifier.fillMaxWidth().height(200.dp).semantics { contentDescription = description }) {
        val textHeight = measurer.measure("0", textStyle).size.height
        val plotTop = textHeight + 4.dp.toPx()
        val plotBottom = size.height - textHeight - 8.dp.toPx()
        fun y(value: Long) = plotBottom - (value - bottom).toFloat() / (top - bottom).coerceAtLeast(1L) * (plotBottom - plotTop)
        val amounts = setOf(top, 0L, bottom).associateWith { measurer.measure(chart.shown(it), textStyle) }
        val left = amounts.values.maxOf { it.size.width } + 8.dp.toPx()
        amounts.forEach { (value, text) ->
            drawText(text, topLeft = Offset(0f, y(value) - textHeight / 2f))
            drawLine(gridColor, Offset(left, y(value)), Offset(size.width, y(value)), 1.dp.toPx())
        }
        val labels = chart.points.map { measurer.measure(it.label, textStyle, maxLines = 1) }
        val side = maxOf(labels.first().size.width, labels.last().size.width) / 2f + 4.dp.toPx()
        val step = (size.width - left - 2 * side) / (values.size - 1)
        val places = values.mapIndexed { index, value -> Offset(left + side + step * index, y(value)) }
        val path = Path().apply { places.forEachIndexed { index, place -> if (index == 0) moveTo(place.x, place.y) else lineTo(place.x, place.y) } }
        drawPath(path, lineColor, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        places.forEach { drawCircle(lineColor, 4.dp.toPx(), it) }
        // Labels that would overlap are left out: every second, every third, and so on.
        val every = kotlin.math.ceil((labels.maxOf { it.size.width } + 8.dp.toPx()) / step).toInt().coerceAtLeast(1)
        labels.forEachIndexed { index, label -> if (index % every == 0) drawText(label, topLeft = Offset(places[index].x - label.size.width / 2f, size.height - textHeight)) }
    }
    LabelAndValue("Highest", chart.shown(values.max()))
    LabelAndValue("Lowest", chart.shown(values.min()))
}

@Composable
private fun LabelAndValue(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
    }
}
