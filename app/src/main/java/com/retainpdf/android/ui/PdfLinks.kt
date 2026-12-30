package com.retainpdf.android.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.*
import kotlinx.coroutines.ensureActive

internal data class PdfLink(val areas: List<Rect>, val target: ReaderPosition) {
    operator fun contains(point: Offset) = areas.any { it.contains(point) }
}

/** PDF 坐标原点在左下角。触点已经由 PageViewport 撤销缩放和平移。 */
internal class PdfPageSpace(
    private val left: Float, private val bottom: Float, private val width: Float, private val height: Float,
    private val rotation: Int,
) {
    init {
        require(width.isFinite() && height.isFinite() && width > 0f && height > 0f)
    }

    private fun point(x: Float, y: Float): Offset {
        val u = (x - left) / width
        val v = (y - bottom) / height
        return when (rotation) {
            90 -> Offset(v, u)
            180 -> Offset(1f - u, v)
            270 -> Offset(1f - v, 1f - u)
            else -> Offset(u, 1f - v)
        }
    }

    fun area(x1: Float, y1: Float, x2: Float, y2: Float): Rect? {
        if (!x1.isFinite() || !x2.isFinite() || !y1.isFinite() || !y2.isFinite()) return null
        val a = point(x1, y1)
        val b = point(x2, y2)
        val box = Rect(minOf(a.x, b.x).coerceAtLeast(0f), minOf(a.y, b.y).coerceAtLeast(0f),
            maxOf(a.x, b.x).coerceAtMost(1f), maxOf(a.y, b.y).coerceAtMost(1f))
        return box.takeIf { it.width > 0f && it.height > 0f }
    }

    // 跨行链接可能用一个大矩形包住数个 QuadPoints 区域，行间空白应留给段落对照。
    fun linkAreas(bounds: Rect, points: FloatArray?): List<Rect> {
        if (points == null || points.isEmpty() || points.size % 8 != 0) return listOf(bounds)
        val areas = mutableListOf<Rect>()
        for (i in points.indices step 8) {
            val x = i until i + 8 step 2
            val box = area(x.minOf { points[it] }, x.minOf { points[it + 1] },
                x.maxOf { points[it] }, x.maxOf { points[it + 1] }) ?: continue
            val visible = bounds.intersect(box)
            if (!visible.isEmpty) areas.add(visible)
        }
        return areas.ifEmpty { listOf(bounds) }
    }

    fun fraction(x: Int?, y: Int?): Float {
        val anchor = if (rotation == 90 || rotation == 270) x else y
        if (anchor == null || anchor == -1) return 0f
        return point((x ?: 0).toFloat(), (y ?: 0).toFloat()).y.coerceIn(0f, 0.9999f)
    }
}

private fun PDPage.space() = cropBox.let { PdfPageSpace(it.lowerLeftX, it.lowerLeftY, it.width, it.height, rotation) }

private fun PDAnnotationLink.internalTarget(document: PDDocument): ReaderPosition? {
    // 只解释本文件内的目的地。外部网址、跨文件动作和附加动作均不执行。
    val dest = if (cosObject.containsKey(COSName.A)) (action as? PDActionGoTo)?.destination else destination
    val target = when (dest) {
        is PDPageDestination -> dest
        is PDNamedDestination -> document.documentCatalog.findNamedDestinationPage(dest)
        else -> null
    } ?: return null
    val index = target.page?.let { document.pages.indexOf(it) } ?: target.pageNumber
    if (index !in 0 until document.numberOfPages) return null
    val space = document.getPage(index).space()
    val fraction = when (target) {
        is PDPageXYZDestination -> space.fraction(target.left, target.top)
        is PDPageFitRectangleDestination -> space.fraction(target.left, target.top)
        is PDPageFitWidthDestination -> space.fraction(null, target.top)
        is PDPageFitHeightDestination -> space.fraction(target.left, null)
        else -> 0f
    }
    return ReaderPosition(index, fraction)
}

internal suspend fun PdfDocumentHolder.readLinks(page: Int): List<PdfLink> = readPdf { document, job ->
    val current = document.getPage(page)
    val space = current.space()
    current.annotations.mapNotNull { link ->
        job.ensureActive()
        if (link !is PDAnnotationLink || link.isHidden || link.isNoView || link.isInvisible) return@mapNotNull null
        try {
            val r = link.rectangle ?: return@mapNotNull null
            val area = space.area(r.lowerLeftX, r.lowerLeftY, r.upperRightX, r.upperRightY) ?: return@mapNotNull null
            val target = link.internalTarget(document) ?: return@mapNotNull null
            PdfLink(space.linkAreas(area, link.quadPoints), target)
        } catch (_: Exception) {
            // 一个损坏的目标不影响本页的其他链接。
            null
        }
    }
}
