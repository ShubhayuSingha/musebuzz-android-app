package com.musebuzz.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
fun SleekPlayIcon(
    tint: Color = Color.White,
    size: Dp = 28.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val h = this.size.height
        val w = this.size.width
        val path = Path().apply {
            moveTo(w * 0.28f, h * 0.18f)
            lineTo(w * 0.82f, h * 0.50f)
            lineTo(w * 0.28f, h * 0.82f)
            close()
        }
        drawPath(path = path, color = tint)
    }
}

@Composable
fun SleekPauseIcon(
    tint: Color = Color.White,
    size: Dp = 28.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val h = this.size.height
        val w = this.size.width
        val barWidth = 4.5.dp.toPx()
        val barHeight = h * 0.60f
        val top = (h - barHeight) / 2

        drawLine(color = tint, start = Offset(w * 0.35f, top), end = Offset(w * 0.35f, top + barHeight), strokeWidth = barWidth, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.65f, top), end = Offset(w * 0.65f, top + barHeight), strokeWidth = barWidth, cap = StrokeCap.Round)
    }
}

@Composable
fun SleekNextIcon(
    tint: Color = Color.White,
    size: Dp = 24.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val h = this.size.height
        val w = this.size.width
        val path = Path().apply {
            moveTo(w * 0.20f, h * 0.22f)
            lineTo(w * 0.65f, h * 0.50f)
            lineTo(w * 0.20f, h * 0.78f)
            close()
        }
        drawPath(path = path, color = tint)

        val barWidth = 2.5.dp.toPx()
        drawLine(color = tint, start = Offset(w * 0.76f, h * 0.24f), end = Offset(w * 0.76f, h * 0.76f), strokeWidth = barWidth, cap = StrokeCap.Round)
    }
}

@Composable
fun SleekPreviousIcon(
    tint: Color = Color.White,
    size: Dp = 24.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val h = this.size.height
        val w = this.size.width
        val path = Path().apply {
            moveTo(w * 0.80f, h * 0.22f)
            lineTo(w * 0.35f, h * 0.50f)
            lineTo(w * 0.80f, h * 0.78f)
            close()
        }
        drawPath(path = path, color = tint)

        val barWidth = 2.5.dp.toPx()
        drawLine(color = tint, start = Offset(w * 0.24f, h * 0.24f), end = Offset(w * 0.24f, h * 0.76f), strokeWidth = barWidth, cap = StrokeCap.Round)
    }
}

@Composable
fun SleekShuffleIcon(
    tint: Color = Color.Gray,
    size: Dp = 20.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val h = this.size.height
        val w = this.size.width
        val stroke = 2.dp.toPx()

        drawLine(color = tint, start = Offset(w * 0.15f, h * 0.30f), end = Offset(w * 0.40f, h * 0.30f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.40f, h * 0.30f), end = Offset(w * 0.65f, h * 0.70f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.65f, h * 0.70f), end = Offset(w * 0.85f, h * 0.70f), strokeWidth = stroke, cap = StrokeCap.Round)

        drawLine(color = tint, start = Offset(w * 0.15f, h * 0.70f), end = Offset(w * 0.40f, h * 0.70f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.40f, h * 0.70f), end = Offset(w * 0.65f, h * 0.30f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.65f, h * 0.30f), end = Offset(w * 0.85f, h * 0.30f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
fun SleekRepeatIcon(
    tint: Color = Color.Gray,
    size: Dp = 20.dp,
    isOne: Boolean = false
) {
    Canvas(modifier = Modifier.size(size)) {
        val h = this.size.height
        val w = this.size.width
        val stroke = 2.dp.toPx()

        val path = Path().apply {
            moveTo(w * 0.25f, h * 0.45f)
            lineTo(w * 0.25f, h * 0.30f)
            lineTo(w * 0.75f, h * 0.30f)
            lineTo(w * 0.75f, h * 0.55f)
        }
        drawPath(path = path, color = tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))

        val path2 = Path().apply {
            moveTo(w * 0.75f, h * 0.55f)
            lineTo(w * 0.75f, h * 0.70f)
            lineTo(w * 0.25f, h * 0.70f)
            lineTo(w * 0.25f, h * 0.45f)
        }
        drawPath(path = path2, color = tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))

        if (isOne) {
            drawLine(
                color = tint,
                start = Offset(w * 0.50f, h * 0.40f),
                end = Offset(w * 0.50f, h * 0.60f),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round
            )
            drawLine(
                color = tint,
                start = Offset(w * 0.44f, h * 0.45f),
                end = Offset(w * 0.50f, h * 0.40f),
                strokeWidth = 1.6.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
fun SleekQueueIcon(
    tint: Color = Color.White,
    size: Dp = 20.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val h = this.size.height
        val w = this.size.width
        val stroke = 2.2.dp.toPx()

        drawLine(color = tint, start = Offset(w * 0.15f, h * 0.28f), end = Offset(w * 0.60f, h * 0.28f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.15f, h * 0.50f), end = Offset(w * 0.60f, h * 0.50f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.15f, h * 0.72f), end = Offset(w * 0.45f, h * 0.72f), strokeWidth = stroke, cap = StrokeCap.Round)

        val notePath = Path().apply {
            moveTo(w * 0.72f, h * 0.35f)
            lineTo(w * 0.90f, h * 0.50f)
            lineTo(w * 0.72f, h * 0.65f)
            close()
        }
        drawPath(path = notePath, color = tint)
    }
}

@Composable
fun SleekMicIcon(
    tint: Color = Color.Gray,
    size: Dp = 20.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val h = this.size.height
        val w = this.size.width
        val stroke = 2.dp.toPx()

        val micPath = Path().apply {
            moveTo(w * 0.38f, h * 0.25f)
            lineTo(w * 0.62f, h * 0.25f)
            lineTo(w * 0.62f, h * 0.55f)
            lineTo(w * 0.38f, h * 0.55f)
            close()
        }
        drawPath(path = micPath, color = tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))

        val arcPath = Path().apply {
            moveTo(w * 0.28f, h * 0.45f)
            cubicTo(w * 0.28f, h * 0.70f, w * 0.72f, h * 0.70f, w * 0.72f, h * 0.45f)
        }
        drawPath(path = arcPath, color = tint, style = Stroke(width = stroke, cap = StrokeCap.Round))

        drawLine(color = tint, start = Offset(w * 0.50f, h * 0.68f), end = Offset(w * 0.50f, h * 0.82f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.35f, h * 0.82f), end = Offset(w * 0.65f, h * 0.82f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
fun SleekChevronDown(
    tint: Color = Color.White,
    size: Dp = 20.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val h = this.size.height
        val w = this.size.width
        val stroke = 2.dp.toPx()

        val path = Path().apply {
            moveTo(w * 0.25f, h * 0.38f)
            lineTo(w * 0.50f, h * 0.62f)
            lineTo(w * 0.75f, h * 0.38f)
        }
        drawPath(path = path, color = tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun SleekDragHandleIcon(
    tint: Color = Color.Gray,
    size: Dp = 18.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val h = this.size.height
        val w = this.size.width
        val radius = 1.6.dp.toPx()

        drawCircle(color = tint, radius = radius, center = Offset(w * 0.35f, h * 0.25f))
        drawCircle(color = tint, radius = radius, center = Offset(w * 0.65f, h * 0.25f))

        drawCircle(color = tint, radius = radius, center = Offset(w * 0.35f, h * 0.50f))
        drawCircle(color = tint, radius = radius, center = Offset(w * 0.65f, h * 0.50f))

        drawCircle(color = tint, radius = radius, center = Offset(w * 0.35f, h * 0.75f))
        drawCircle(color = tint, radius = radius, center = Offset(w * 0.65f, h * 0.75f))
    }
}

@Composable
fun SleekHeartIcon(
    isLiked: Boolean,
    size: Dp = 24.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val heartPath = Path().apply {
            moveTo(w * 0.5f, h * 0.8f)
            cubicTo(w * 0.15f, h * 0.55f, w * 0.05f, h * 0.32f, w * 0.25f, h * 0.18f)
            cubicTo(w * 0.38f, h * 0.10f, w * 0.47f, h * 0.22f, w * 0.5f, h * 0.28f)
            cubicTo(w * 0.53f, h * 0.22f, w * 0.62f, h * 0.10f, w * 0.75f, h * 0.18f)
            cubicTo(w * 0.95f, h * 0.32f, w * 0.85f, h * 0.55f, w * 0.5f, h * 0.8f)
            close()
        }
        if (isLiked) {
            drawPath(path = heartPath, color = Color(0xFFC084FC))
        } else {
            drawPath(
                path = heartPath,
                color = Color.Gray,
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
        }
    }
}

@Composable
fun SleekTrashIcon(
    tint: Color = Color.Gray,
    size: Dp = 18.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val h = this.size.height
        val w = this.size.width
        val stroke = 1.8.dp.toPx()

        drawLine(color = tint, start = Offset(w * 0.20f, h * 0.30f), end = Offset(w * 0.80f, h * 0.30f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.35f, h * 0.20f), end = Offset(w * 0.65f, h * 0.20f), strokeWidth = stroke, cap = StrokeCap.Round)

        val bodyPath = Path().apply {
            moveTo(w * 0.28f, h * 0.30f)
            lineTo(w * 0.32f, h * 0.82f)
            lineTo(w * 0.68f, h * 0.82f)
            lineTo(w * 0.72f, h * 0.30f)
        }
        drawPath(path = bodyPath, color = tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun SleekHomeIcon(
    tint: Color = Color.White,
    size: Dp = 22.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = 2.dp.toPx()
        val path = Path().apply {
            moveTo(w * 0.15f, h * 0.45f)
            lineTo(w * 0.50f, h * 0.18f)
            lineTo(w * 0.85f, h * 0.45f)
            lineTo(w * 0.85f, h * 0.82f)
            lineTo(w * 0.15f, h * 0.82f)
            close()
        }
        drawPath(path = path, color = tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun SleekSearchIcon(
    tint: Color = Color.White,
    size: Dp = 22.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = 2.dp.toPx()
        val radius = w * 0.26f
        val center = Offset(w * 0.42f, h * 0.42f)
        drawCircle(color = tint, radius = radius, center = center, style = Stroke(width = stroke))
        drawLine(
            color = tint,
            start = Offset(center.x + radius * 0.7f, center.y + radius * 0.7f),
            end = Offset(w * 0.82f, h * 0.82f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
fun SleekLibraryIcon(
    tint: Color = Color.White,
    size: Dp = 22.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = 2.dp.toPx()
        drawLine(color = tint, start = Offset(w * 0.24f, h * 0.22f), end = Offset(w * 0.24f, h * 0.80f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.46f, h * 0.22f), end = Offset(w * 0.46f, h * 0.80f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.68f, h * 0.25f), end = Offset(w * 0.80f, h * 0.80f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
fun SleekPlusIcon(
    tint: Color = Color.White,
    size: Dp = 20.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = 2.dp.toPx()
        drawLine(color = tint, start = Offset(w * 0.20f, h * 0.50f), end = Offset(w * 0.80f, h * 0.50f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.50f, h * 0.20f), end = Offset(w * 0.50f, h * 0.80f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
fun SleekUserIcon(
    tint: Color = Color.White,
    size: Dp = 20.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = 1.8.dp.toPx()
        val headRadius = w * 0.22f
        drawCircle(color = tint, radius = headRadius, center = Offset(w * 0.50f, h * 0.32f), style = Stroke(width = stroke))

        val bodyPath = Path().apply {
            moveTo(w * 0.20f, h * 0.85f)
            cubicTo(w * 0.22f, h * 0.62f, w * 0.78f, h * 0.62f, w * 0.80f, h * 0.85f)
        }
        drawPath(path = bodyPath, color = tint, style = Stroke(width = stroke, cap = StrokeCap.Round))
    }
}

@Composable
fun SleekDiscIcon(
    tint: Color = Color.White,
    size: Dp = 20.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = 1.8.dp.toPx()
        val radius = w * 0.40f
        drawCircle(color = tint, radius = radius, center = Offset(w * 0.50f, h * 0.50f), style = Stroke(width = stroke))
        drawCircle(color = tint, radius = radius * 0.32f, center = Offset(w * 0.50f, h * 0.50f), style = Stroke(width = stroke))
    }
}

@Composable
fun SleekShareIcon(
    tint: Color = Color.White,
    size: Dp = 20.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = 1.8.dp.toPx()
        val r = 2.2.dp.toPx()

        val p1 = Offset(w * 0.72f, h * 0.26f)
        val p2 = Offset(w * 0.28f, h * 0.50f)
        val p3 = Offset(w * 0.72f, h * 0.74f)

        drawLine(color = tint, start = p2, end = p1, strokeWidth = stroke)
        drawLine(color = tint, start = p2, end = p3, strokeWidth = stroke)

        drawCircle(color = tint, radius = r, center = p1)
        drawCircle(color = tint, radius = r, center = p2)
        drawCircle(color = tint, radius = r, center = p3)
    }
}

@Composable
fun SleekCloseIcon(
    tint: Color = Color.White,
    size: Dp = 20.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = 2.dp.toPx()
        drawLine(color = tint, start = Offset(w * 0.25f, h * 0.25f), end = Offset(w * 0.75f, h * 0.75f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(w * 0.75f, h * 0.25f), end = Offset(w * 0.25f, h * 0.75f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
fun SleekMoreVertIcon(
    tint: Color = Color.Gray,
    size: Dp = 20.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val radius = 2.dp.toPx()
        drawCircle(color = tint, radius = radius, center = Offset(w * 0.5f, h * 0.25f))
        drawCircle(color = tint, radius = radius, center = Offset(w * 0.5f, h * 0.50f))
        drawCircle(color = tint, radius = radius, center = Offset(w * 0.5f, h * 0.75f))
    }
}

@Composable
fun SongDownloadIndicator(
    status: com.musebuzz.app.data.local.DownloadStatus,
    isDownloaded: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 14.dp
) {
    if (isDownloaded || status is com.musebuzz.app.data.local.DownloadStatus.Completed) {
        SleekDownloadedIcon(
            modifier = modifier,
            tint = Color(0xFF10B981),
            size = size
        )
    } else if (status is com.musebuzz.app.data.local.DownloadStatus.Progress) {
        CircularProgressIndicator(
            progress = { status.progress },
            modifier = modifier.size(size),
            color = Color(0xFF10B981),
            trackColor = Color(0xFF27272A),
            strokeWidth = 1.8.dp
        )
    } else if (status is com.musebuzz.app.data.local.DownloadStatus.Queued) {
        Canvas(modifier = modifier.size(size)) {
            val stroke = 1.5.dp.toPx()
            drawCircle(
                color = Color(0xFF71717A),
                radius = (this.size.minDimension - stroke) / 2f,
                style = Stroke(width = stroke)
            )
        }
    } else if (status is com.musebuzz.app.data.local.DownloadStatus.Failed) {
        Canvas(modifier = modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val stroke = 1.5.dp.toPx()
            val color = Color(0xFFEF4444)
            drawLine(color = color, start = Offset(w * 0.25f, h * 0.25f), end = Offset(w * 0.75f, h * 0.75f), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(color = color, start = Offset(w * 0.75f, h * 0.25f), end = Offset(w * 0.25f, h * 0.75f), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}

@Composable
fun SleekDownloadedIcon(
    modifier: Modifier = Modifier,
    tint: Color = Color(0xFF10B981),
    size: Dp = 15.dp
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height

        drawCircle(
            color = tint.copy(alpha = 0.18f),
            radius = w * 0.48f,
            center = Offset(w / 2, h / 2)
        )

        val stroke = 1.6.dp.toPx()
        drawLine(
            color = tint,
            start = Offset(w * 0.5f, h * 0.28f),
            end = Offset(w * 0.5f, h * 0.64f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )

        val arrowPath = Path().apply {
            moveTo(w * 0.33f, h * 0.50f)
            lineTo(w * 0.5f, h * 0.67f)
            lineTo(w * 0.67f, h * 0.50f)
        }
        drawPath(
            path = arrowPath,
            color = tint,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
fun SleekSettingsIcon(
    tint: Color = Color.White,
    size: Dp = 20.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = 1.8.dp.toPx()
        val radius = w * 0.22f
        drawCircle(color = tint, radius = radius, center = Offset(w * 0.5f, h * 0.5f), style = Stroke(width = stroke))
        for (i in 0 until 6) {
            val angle = Math.toRadians(i * 60.0)
            val cx = (w * 0.5f + Math.cos(angle) * w * 0.36f).toFloat()
            val cy = (h * 0.5f + Math.sin(angle) * h * 0.36f).toFloat()
            drawCircle(color = tint, radius = 1.8.dp.toPx(), center = Offset(cx, cy))
        }
    }
}

@Composable
fun SleekGridViewIcon(
    tint: Color = Color.White,
    size: Dp = 18.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val gap = 2.5.dp.toPx()
        val boxW = (w - gap) / 2
        val boxH = (h - gap) / 2
        val corner = 1.5.dp.toPx()

        drawRoundRect(color = tint, topLeft = Offset(0f, 0f), size = androidx.compose.ui.geometry.Size(boxW, boxH), cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner, corner))
        drawRoundRect(color = tint, topLeft = Offset(boxW + gap, 0f), size = androidx.compose.ui.geometry.Size(boxW, boxH), cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner, corner))
        drawRoundRect(color = tint, topLeft = Offset(0f, boxH + gap), size = androidx.compose.ui.geometry.Size(boxW, boxH), cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner, corner))
        drawRoundRect(color = tint, topLeft = Offset(boxW + gap, boxH + gap), size = androidx.compose.ui.geometry.Size(boxW, boxH), cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner, corner))
    }
}

@Composable
fun SleekListViewIcon(
    tint: Color = Color.White,
    size: Dp = 18.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = 2.dp.toPx()

        val y1 = h * 0.22f
        val y2 = h * 0.50f
        val y3 = h * 0.78f

        drawLine(color = tint, start = Offset(0f, y1), end = Offset(w, y1), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(0f, y2), end = Offset(w, y2), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color = tint, start = Offset(0f, y3), end = Offset(w, y3), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
fun SleekCompactGridIcon(
    tint: Color = Color.White,
    size: Dp = 18.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val gap = 1.8.dp.toPx()
        val boxW = (w - gap * 2) / 3
        val boxH = (h - gap * 2) / 3
        val corner = 1.dp.toPx()

        for (row in 0..2) {
            for (col in 0..2) {
                val x = col * (boxW + gap)
                val y = row * (boxH + gap)
                drawRoundRect(color = tint, topLeft = Offset(x, y), size = androidx.compose.ui.geometry.Size(boxW, boxH), cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner, corner))
            }
        }
    }
}

@Composable
fun SleekSparkleIcon(
    tint: Color = Color.White,
    size: Dp = 22.dp
) {
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height

        // Main 4-point sparkle in the center
        val mainPath = Path().apply {
            val cx = w * 0.52f
            val cy = h * 0.48f
            val rX = w * 0.42f
            val rY = h * 0.42f

            moveTo(cx, cy - rY)
            quadraticTo(cx, cy, cx + rX, cy)
            quadraticTo(cx, cy, cx, cy + rY)
            quadraticTo(cx, cy, cx - rX, cy)
            quadraticTo(cx, cy, cx, cy - rY)
            close()
        }
        drawPath(path = mainPath, color = tint)

        // Small secondary sparkle at top-left
        val smallPath = Path().apply {
            val cx = w * 0.20f
            val cy = h * 0.20f
            val r = w * 0.16f

            moveTo(cx, cy - r)
            quadraticTo(cx, cy, cx + r, cy)
            quadraticTo(cx, cy, cx, cy + r)
            quadraticTo(cx, cy, cx - r, cy)
            quadraticTo(cx, cy, cx, cy - r)
            close()
        }
        drawPath(path = smallPath, color = tint)
    }
}


