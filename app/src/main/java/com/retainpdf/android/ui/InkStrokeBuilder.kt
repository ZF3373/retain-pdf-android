package com.retainpdf.android.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.retainpdf.android.data.InkPoint

/** 一次落笔独立采样。坐标在页内，速度和笔锋长度按屏幕 dp 计算，保存的 pressure 已是最终线宽倍率。 */
internal class InkStrokeBuilder(
    private val brush: InkBrush,
    private val size: IntSize,
    private val pxPerDp: Float,
) {
    val points = mutableStateListOf<InkPoint>()
    private val smoothingMs = brush.stability * 0.24f + (100 - brush.flow) * 0.09f
    private val lagLimit = (0.5f + brush.stability * 0.03f + (100 - brush.flow) * 0.015f) * pxPerDp
    private val responseMs = 2f + (100 - brush.flow) * 0.12f
    private val lateralMs = brush.stability * 0.84f
    private val turnThreshold = (1f + brush.stability * 0.008f) * pxPerDp
    private var velocity = Offset.Zero
    private var velocityWeight = 0f
    private var direction = Offset.Zero
    private var previous = Offset.Zero
    private var previousTime = 0L
    private var initialPressure: Float? = null
    private var lastPressure: Float? = null
    private var factor = 1f
    private var length = 0f
    private var started = false

    fun add(position: Offset, time: Long, pressure: Float?, end: Boolean = false) {
        // 部分无压感笔也标为 Stylus，整笔只报 0.5 或 1。暂用速度模拟，出现真实变化后
        // 本笔始终按笔压处理，即便再次报满压。抬笔的 0 和丢失的采样沿用前值。
        if (pressure != null && pressure.isFinite() && pressure > 0f) {
            if (initialPressure == null) initialPressure = pressure
            if (lastPressure != null || pressure != initialPressure || (pressure != 0.5f && pressure != 1f)) {
                lastPressure = pressure
            }
        }
        val last = points.lastOrNull()
        val delta = position - previous
        val dt = (time - previousTime).coerceIn(1L, 100L).toFloat()
        previous = position
        previousTime = time
        if (last == null) {
            factor = brush.widthFactor(lastPressure, 0.5f, 0.5f)
            points.add(position.inkPoint(size, factor))
            return
        }

        val from = last.offset(size)
        val filtered = stabilize(position - from, delta / dt, dt)
        if (delta.getDistanceSquared() > 0f && velocity.getDistanceSquared() > 0f) {
            // 用平滑的速度和方向估算提按。起笔时按实际累计权重归一化，真实笔压单独响应。
            val speed = velocity.getDistance() / velocityWeight / pxPerDp
            val fast = ((speed - 0.08f) / 1.05f).coerceIn(0f, 1f)
            val vertical = velocity.y * velocity.y / velocity.getDistanceSquared()
            val target = brush.widthFactor(lastPressure, fast, vertical)
            factor += (target - factor) * (dt / (dt + responseMs))
        } else if (!end && length == 0f) {
            // 原地按下加力也能写出墨点，抬起时保留最重的一次。
            factor = maxOf(factor, brush.widthFactor(lastPressure, 0.5f, 0.5f))
            points[0] = last.copy(pressure = factor)
        }

        val point = (if (end) position else from + filtered).inkPoint(size, factor)
        if (point.x != last.x || point.y != last.y) {
            length += (point.offset(size) - from).getDistance() / pxPerDp
            points.add(point)
        }

        if (brush.nib != Nib.PEN || brush.sensitivity == 0 || length < 2f) return
        if (!started && (length >= 6f || end)) {
            taper(start = true, distance = minOf(4f, length * 0.4f))
            started = true
        }
        if (end) taper(start = false, distance = minOf(7f, length * 0.5f))
    }

    private fun stabilize(gap: Offset, sampleVelocity: Offset, dt: Float): Offset {
        // 沿笔画方向限制跟笔距离。横向单独滤波，快写时不会把细小的侧向抖动一起放大。
        val follow = maxOf(dt / (dt + smoothingMs), 1f - lagLimit / gap.getDistance().coerceAtLeast(0.001f))
        val blend = dt / (dt + lateralMs)
        velocity += (sampleVelocity - velocity) * blend
        velocityWeight += (1f - velocityWeight) * blend
        direction += (velocity - direction) * blend
        val step = gap * follow
        if (blend >= follow || direction.getDistanceSquared() == 0f) return step

        val axis = direction / direction.getDistance()
        val sideways = gap - axis * (gap.x * axis.x + gap.y * axis.y)
        // 从偏离约 1–2 dp 开始逐步放开，超过三倍时按转折处理，避免横折、钩和小圈被拉直。
        val turn = ((sideways.getDistance() / turnThreshold - 1f) * 0.5f).coerceIn(0f, 1f)
        if (turn > 0f) {
            val catchUp = turn * 0.5f
            direction += (sampleVelocity - direction) * catchUp
            velocity += (sampleVelocity - velocity) * catchUp
            velocityWeight += (1f - velocityWeight) * catchUp
        }
        return step - sideways * ((follow - blend) * (1f - turn))
    }

    // 只收窄靠近端点的一小段。稀疏采样时在边界补点，避免一条长直线整段变成三角形。
    private fun taper(start: Boolean, distance: Float) {
        val step = if (start) 1 else -1
        var i = if (start) 0 else points.lastIndex
        var remaining = distance * pxPerDp
        val strength = brush.sensitivity / 100f * (if (start) 0.72f else 0.88f)
        while (i + step in points.indices && remaining > 0f) {
            val a = points[i]
            val b = points[i + step]
            val segment = (b.offset(size) - a.offset(size)).getDistance()
            val scale = 1f - strength * remaining / (distance * pxPerDp)
            points[i] = a.copy(pressure = (a.pressure * scale).coerceAtLeast(0.15f))
            if (segment > remaining) {
                val t = remaining / segment
                points.add(maxOf(i, i + step), InkPoint(
                    a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t,
                    a.pressure + (b.pressure - a.pressure) * t,
                ))
                break
            }
            remaining -= segment
            i += step
        }
    }
}
