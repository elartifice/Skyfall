package dev.skyfall.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

enum class SkyIconKind {
    Mic, Send, Stop, Settings, Back, Close,
    Open, Tap, Scroll, Type, Answer, Alert,
}

@Composable
fun SkyIcon(kind: SkyIconKind, modifier: Modifier = Modifier, tint: Color) {
    Canvas(modifier) {
        val stroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
        val w = size.width
        val h = size.height
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            drawLine(tint, Offset(x1, y1), Offset(x2, y2), strokeWidth = stroke.width, cap = StrokeCap.Round)
        }
        when (kind) {
            SkyIconKind.Mic -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.36f, h * 0.12f),
                    size = Size(w * 0.28f, h * 0.42f),
                    cornerRadius = CornerRadius(w * 0.14f, w * 0.14f),
                    style = stroke,
                )
                drawArc(
                    color = tint,
                    startAngle = 20f,
                    sweepAngle = 140f,
                    useCenter = false,
                    topLeft = Offset(w * 0.22f, h * 0.28f),
                    size = Size(w * 0.56f, h * 0.42f),
                    style = stroke,
                )
                line(w * 0.5f, h * 0.70f, w * 0.5f, h * 0.84f)
                line(w * 0.34f, h * 0.84f, w * 0.66f, h * 0.84f)
            }
            SkyIconKind.Send -> {
                line(w * 0.5f, h * 0.78f, w * 0.5f, h * 0.24f)
                line(w * 0.5f, h * 0.24f, w * 0.28f, h * 0.46f)
                line(w * 0.5f, h * 0.24f, w * 0.72f, h * 0.46f)
            }
            SkyIconKind.Stop -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.30f, h * 0.30f),
                    size = Size(w * 0.40f, h * 0.40f),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                )
            }
            SkyIconKind.Settings -> {
                drawCircle(color = tint, radius = w * 0.16f, style = stroke)
                drawCircle(color = tint, radius = w * 0.34f, style = stroke)
            }
            SkyIconKind.Back -> {
                line(w * 0.62f, h * 0.24f, w * 0.34f, h * 0.50f)
                line(w * 0.34f, h * 0.50f, w * 0.62f, h * 0.76f)
            }
            SkyIconKind.Close -> {
                line(w * 0.32f, h * 0.32f, w * 0.68f, h * 0.68f)
                line(w * 0.68f, h * 0.32f, w * 0.32f, h * 0.68f)
            }
            SkyIconKind.Open -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.22f, h * 0.28f),
                    size = Size(w * 0.40f, h * 0.46f),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                    style = stroke,
                )
                line(w * 0.52f, h * 0.36f, w * 0.76f, h * 0.20f)
                line(w * 0.62f, h * 0.20f, w * 0.76f, h * 0.20f)
                line(w * 0.76f, h * 0.20f, w * 0.76f, h * 0.34f)
            }
            SkyIconKind.Tap -> {
                drawCircle(color = tint, radius = w * 0.12f, center = Offset(w * 0.42f, h * 0.58f))
                drawCircle(color = tint, radius = w * 0.26f, center = Offset(w * 0.42f, h * 0.58f), style = stroke)
            }
            SkyIconKind.Scroll -> {
                line(w * 0.5f, h * 0.22f, w * 0.5f, h * 0.78f)
                line(w * 0.5f, h * 0.22f, w * 0.36f, h * 0.36f)
                line(w * 0.5f, h * 0.22f, w * 0.64f, h * 0.36f)
                line(w * 0.5f, h * 0.78f, w * 0.36f, h * 0.64f)
                line(w * 0.5f, h * 0.78f, w * 0.64f, h * 0.64f)
            }
            SkyIconKind.Type -> {
                line(w * 0.28f, h * 0.34f, w * 0.72f, h * 0.34f)
                line(w * 0.28f, h * 0.50f, w * 0.72f, h * 0.50f)
                line(w * 0.28f, h * 0.66f, w * 0.56f, h * 0.66f)
            }
            SkyIconKind.Answer -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.18f, h * 0.22f),
                    size = Size(w * 0.64f, h * 0.42f),
                    cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
                    style = stroke,
                )
                line(w * 0.32f, h * 0.64f, w * 0.28f, h * 0.80f)
            }
            SkyIconKind.Alert -> {
                drawCircle(color = tint, radius = w * 0.32f, style = stroke)
                line(w * 0.5f, h * 0.32f, w * 0.5f, h * 0.58f)
                drawCircle(color = tint, radius = w * 0.045f, center = Offset(w * 0.5f, h * 0.70f))
            }
        }
    }
}
