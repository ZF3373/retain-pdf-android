package com.retainpdf.android.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.retainpdf.android.data.InkPoint
import kotlin.math.sqrt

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
    private val lateralMs = brush.stability * 1.5f
    private val turnThreshold = 1.5f * pxPerDp
    // 按屏幕 dp 判断停笔。稳定度 50% 时半径为 0.8 dp，关闭稳定时保留微小移动。
    private val restRadius = 0.8f * pxPerDp * sqrt(brush.stability / 50f)
    private val restRadiusSquared = restRadius * restRadius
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
        if (last == null) {
            previous = position
            previousTime = time
            factor = brush.widthFactor(lastPressure, 0.5f, 0.5f)
            points.add(position.inkPoint(size, factor))
            return
        }

        val from = last.offset(size)
        val gap = position - from
        // 相对落笔点判断，慢慢移出范围也能起笔。原地加力保留最重的一次，抬笔不拖尾。
        if (length == 0f && gap.getDistanceSquared() <= restRadiusSquared) {
            if (!end) {
                factor = maxOf(factor, brush.widthFactor(lastPressure, 0.5f, 0.5f))
                points[0] = last.copy(pressure = factor)
            }
            return
        }
        val delta = position - previous
        val dt = (time - previousTime).coerceIn(1L, 100L).toFloat()
        previous = position
        previousTime = time
        val filtered = stabilize(gap, delta / dt, dt)
        // 忽略小于静止半径 1/20 的残余线段，下一次仍从上一个实际落墨点量距离。
        if (!end && filtered.getDistanceSquared() <= restRadiusSquared / 400f) return
        if (delta.getDistanceSquared() > 0f && velocity.getDistanceSquared() > 0f) {
            // 用平滑的速度和方向估算提按。起笔时按实际累计权重归一化，真实笔压单独响应。
            val speed = velocity.getDistance() / velocityWeight / pxPerDp
            val fast = ((speed - 0.08f) / 1.05f).coerceIn(0f, 1f)
            val vertical = velocity.y * velocity.y / velocity.getDistanceSquared()
            val target = brush.widthFactor(lastPressure, fast, vertical)
            factor += (target - factor) * (dt / (dt + responseMs))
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
        // 位移刚超过静止半径时逐渐跟进，快写仍限制跟笔距离。
        val distance = gap.getDistance().coerceAtLeast(0.001f)
        val motion = (1f - restRadiusSquared / (distance * distance)).coerceAtLeast(0f)
        val follow = maxOf(motion * dt / (dt + smoothingMs), 1f - lagLimit / distance)
        val blend = dt / (dt + lateralMs)
        velocity += (sampleVelocity - velocity) * blend
        velocityWeight += (1f - velocityWeight) * blend
        direction += (velocity - direction) * blend
        val step = gap * follow
        val lateral = motion * blend
        // 起笔时方向估计还不充分，先用平均速度，避免把第一两个点的偏差放大成弯钩。
        val heading = velocity + (direction - velocity) * velocityWeight
        if (lateral >= follow || heading.getDistanceSquared() == 0f) return step

        val axis = heading / heading.getDistance()
        val sideways = gap - axis * (gap.x * axis.x + gap.y * axis.y)
        // 偏离 1.5–4.5 dp 时逐步放开。轻摆对方向的影响小，明显转折则立即跟上。
        val turn = ((sideways.getDistance() / turnThreshold - 1f) * 0.5f).coerceIn(0f, 1f)
        if (turn > 0f) {
            val catchUp = turn * turn
            direction += (sampleVelocity - direction) * catchUp
            velocity += (sampleVelocity - velocity) * catchUp
            velocityWeight += (1f - velocityWeight) * catchUp
        }
        return step - sideways * ((follow - lateral) * (1f - turn))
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
