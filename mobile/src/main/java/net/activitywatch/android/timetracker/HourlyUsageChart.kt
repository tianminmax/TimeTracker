package net.activitywatch.android.timetracker

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import app.timetracker.core.ActivityInterval
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import net.activitywatch.android.R

internal data class UsageHour(val label: String, val seconds: Long)

internal fun hourlyUsage(activities: List<ActivityInterval>, date: ZonedDateTime): List<UsageHour> {
    val merged = mutableListOf<Pair<Instant, Instant>>()
    for (activity in activities.sortedBy { it.start }) {
        val last = merged.lastOrNull()
        if (last != null && activity.start <= last.second) {
            merged[merged.lastIndex] = last.first to maxOf(last.second, activity.end)
        } else {
            merged.add(activity.start to activity.end)
        }
    }

    val day = date.toLocalDate()
    val endOfDay = day.plusDays(1).atStartOfDay(date.zone)
    val formatter = DateTimeFormatter.ofPattern("HH:mm")
    return buildList {
        var hour = day.atStartOfDay(date.zone)
        while (hour < endOfDay) {
            val next = minOf(hour.plusHours(1), endOfDay)
            val used = merged.sumOf { (start, end) ->
                val overlapStart = maxOf(start, hour.toInstant())
                val overlapEnd = minOf(end, next.toInstant())
                if (overlapStart < overlapEnd) Duration.between(overlapStart, overlapEnd).toMillis() else 0
            }
            add(UsageHour(hour.format(formatter), used / 1_000))
            hour = next
        }
    }
}

class HourlyUsageChart(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private val labelSize = 10 * density
    private val ink = context.getColor(R.color.page_muted)
    private val grid = context.getColor(R.color.page_outline)
    private val fill = context.getColor(R.color.page_accent)

    internal var hours: List<UsageHour> = emptyList()
        set(value) {
            field = value
            contentDescription = value.filter { it.seconds > 0 }.joinToString { hour ->
                context.getString(R.string.usage_hour_value, hour.label, hour.seconds / 60)
            }.ifEmpty {
                context.getString(R.string.usage_empty)
            }
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        if (hours.isEmpty()) return
        val bottom = height - 18 * density
        val slot = width.toFloat() / hours.size
        paint.color = grid
        for (index in 0..4) {
            val y = bottom * index / 4
            canvas.drawLine(0f, y, width.toFloat(), y, paint)
        }
        paint.textSize = labelSize
        hours.forEachIndexed { index, hour ->
            val left = index * slot
            val bar = bottom * (hour.seconds / 3_600f).coerceIn(0f, 1f)
            if (bar > 0) {
                paint.color = fill
                canvas.drawRoundRect(left + slot * 0.14f, bottom - bar, left + slot * 0.86f,
                    bottom, density * 2, density * 2, paint)
            }
            if (index % 6 == 0) {
                paint.color = ink
                canvas.drawText(hour.label, left, height - 2 * density, paint)
            }
        }
    }
}
