package com.example.windwidget

import android.graphics.*
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object WindChartRenderer {
    fun render(
        samples: List<WindSample>,
        useKnots: Boolean,
        currentHeading: Float? = null,
        width: Int = 460,
        height: Int = 260
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val padLeft = 10f
        val padTop = 14f
        val padBottom = 26f
        val axisWidth = 58f
        val plotW = (width - padLeft - axisWidth).coerceAtLeast(10f)
        val plotH = (height - padTop - padBottom).coerceAtLeast(10f)

        val factor = if (useKnots) 0.539957f else 1f
        val rawMax = if (samples.isNotEmpty()) {
            samples.maxOf { maxOf(it.avgKmh, it.maxKmh) * factor }
        } else {
            0f
        }
        val scaleMax = (rawMax * 1.15f)
            .coerceAtLeast(if (useKnots) 12f else 18f)
        val stepY = kotlin.math.ceil(scaleMax / 4f / 6f).coerceAtLeast(1f) * 5f
        val roundedMax = stepY * 3f

        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(45, 255, 255, 255)
            strokeWidth = 1f
            pathEffect = DashPathEffect(floatArrayOf(6f, 6f), 0f)
        }
        val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(90, 255, 255, 255)
            strokeWidth = 1.5f
            style = Paint.Style.STROKE
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#B0BEC5")
            textSize = 18f
            textAlign = Paint.Align.LEFT
        }
        val timeLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#90A4AE")
            textSize = 17f
        }

        // Axes de graduation
        val axisY = padTop + plotH
        // Ligne d'axe X (bas)
        canvas.drawLine(padLeft, axisY, padLeft + plotW, axisY, axisPaint)
        // Ligne d'axe Y (droite)
        canvas.drawLine(padLeft + plotW, padTop, padLeft + plotW, axisY, axisPaint)

        // Graduations Y (Vitesse du vent) : 4 graduations (Max, 2/3, 1/3, 0)
        val unitStr = if (useKnots) "kt" else "km/h"
        val yTicks = listOf(
            Pair(0f, roundedMax),
            Pair(1f / 3f, stepY * 2f),
            Pair(2f / 3f, stepY),
            Pair(1f, 0f)
        )
        for ((fraction, value) in yTicks) {
            val y = padTop + plotH * fraction
            if (fraction > 0f && fraction < 1f) {
                canvas.drawLine(padLeft, y, padLeft + plotW, y, gridPaint)
            }

            // Repères de graduation sur l'axe Y
            canvas.drawLine(padLeft + plotW, y, padLeft + plotW + 4f, y, axisPaint)

            val labelText = if (value % 1f == 0f) {
                "${value.toInt()}"
            } else {
                String.format("%.1f", value)
            }
            val displayLabel = if (fraction == 0f) "$labelText $unitStr" else labelText
            val textY = (y + labelPaint.textSize * 0.35f)
                .coerceIn(labelPaint.textSize, height - 4f)
            canvas.drawText(displayLabel, padLeft + plotW + 6f, textY, labelPaint)
        }

        // Graduations X (Horaires / Temps)
        if (samples.isNotEmpty()) {
            val timeFormatter = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
            val tickIndices = if (samples.size < 4) {
                listOf(0, samples.size - 1).distinct()
            } else {
                val step = (samples.size - 1) / 3f
                listOf(0, (step * 1).toInt(), (step * 2).toInt(), samples.size - 1).distinct()
            }

            val stepX = plotW / (samples.size - 1).coerceAtLeast(1)
            for (idx in tickIndices) {
                val x = padLeft + idx * stepX
                if (idx > 0 && idx < samples.size - 1) {
                    canvas.drawLine(x, padTop, x, axisY, gridPaint)
                }
                // Repères de graduation sur l'axe X
                canvas.drawLine(x, axisY, x, axisY + 4f, axisPaint)

                val timeStr = timeFormatter.format(samples[idx].timestamp)
                when (idx) {
                    0 -> {
                        timeLabelPaint.textAlign = Paint.Align.LEFT
                        canvas.drawText(timeStr, x, height - 4f, timeLabelPaint)
                    }
                    samples.size - 1 -> {
                        timeLabelPaint.textAlign = Paint.Align.RIGHT
                        canvas.drawText(timeStr, x, height - 4f, timeLabelPaint)
                    }
                    else -> {
                        timeLabelPaint.textAlign = Paint.Align.CENTER
                        canvas.drawText(timeStr, x, height - 4f, timeLabelPaint)
                    }
                }
            }
        }

        if (samples.size < 2) {
            return bmp
        }

        val stepX = plotW / (samples.size - 1)
        val avgPath = Path()
        val maxPath = Path()
        val fillPath = Path()

        samples.forEachIndexed { idx, s ->
            val x = padLeft + idx * stepX
            val yAvg = padTop + plotH * (1f - ((s.avgKmh * factor) / roundedMax))
            val yMax = padTop + plotH * (1f - ((s.maxKmh * factor) / roundedMax))

            if (idx == 0) {
                avgPath.moveTo(x, yAvg)
                maxPath.moveTo(x, yMax)
                fillPath.moveTo(x, padTop + plotH)
                fillPath.lineTo(x, yAvg)
            } else {
                avgPath.lineTo(x, yAvg)
                maxPath.lineTo(x, yMax)
                fillPath.lineTo(x, yAvg)
            }
        }
        fillPath.lineTo(padLeft + plotW, padTop + plotH)
        fillPath.close()

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                0f, padTop, 0f, padTop + plotH,
                Color.argb(90, 79, 195, 247),
                Color.argb(0, 79, 195, 247),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(fillPath, fillPaint)

        val maxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFB74D")
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(maxPath, maxPaint)

        val avgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#4FC3F7")
            style = Paint.Style.STROKE
            strokeWidth = 4f
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(avgPath, avgPaint)

        // Flèches de direction du vent le long de la courbe moyenne (agrandies 2x)
        val curveArrowPath = Path().apply {
            moveTo(0f, -20f)
            lineTo(11f, 16f)
            lineTo(0f, 8f)
            lineTo(-11f, 16f)
            close()
        }
        val curveArrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFD54F")
            style = Paint.Style.FILL
        }
        val curveArrowOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 15, 25, 40)
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }

        val arrowStep = (samples.size / 6).coerceAtLeast(1)
        samples.forEachIndexed { idx, s ->
            if (idx % arrowStep == 0 || idx == samples.size - 1) {
                val x = padLeft + idx * stepX
                val yAvg = padTop + plotH * (1f - ((s.avgKmh * factor) / roundedMax))
                canvas.save()
                canvas.translate(x, yAvg)
                canvas.rotate(s.headingDeg + 180f)
                canvas.drawPath(curveArrowPath, curveArrowPaint)
                canvas.drawPath(curveArrowPath, curveArrowOutlinePaint)
                canvas.restore()
            }
        }

        // Point final sur la courbe moyenne
        val lastX = padLeft + (samples.size - 1) * stepX
        val lastYAvg = padTop + plotH * (1f - ((samples.last().avgKmh * factor) / roundedMax))
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#4FC3F7")
            style = Paint.Style.FILL
        }
        canvas.drawCircle(lastX, lastYAvg, 5.5f, dotPaint)

        return bmp
    }

    fun renderDirectionArrow(headingDeg: Float, size: Int = 120): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f
        val radius = size / 2f - 5f

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(220, 20, 32, 48)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius, bgPaint)

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#4FC3F7")
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        canvas.drawCircle(cx, cy, radius, ringPaint)

        val len = radius * 0.65f
        val arrowPath = Path().apply {
            moveTo(0f, -len)
            lineTo(len * 0.55f, len * 0.6f)
            lineTo(0f, len * 0.3f)
            lineTo(-len * 0.55f, len * 0.6f)
            close()
        }

        val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFD54F")
            style = Paint.Style.FILL
        }

        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(headingDeg + 180f)
        canvas.drawPath(arrowPath, arrowPaint)
        canvas.restore()

        return bmp
    }
}