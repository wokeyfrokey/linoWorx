package com.worx.ui.assets

import android.graphics.Bitmap

/**
 * Integer pixel crop rectangle for one cell inside a grid sprite atlas.
 */
data class AtlasCellRect(
    val row: Int,
    val col: Int,
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
)

/**
 * Pure JVM-testable grid cell rect calculator for PNG sprite sheets.
 * Computes row-major crop rectangles safely clamped inside `[0, sheetWidth) x [0, sheetHeight)`.
 */
fun computeAtlasCellRects(
    sheetWidth: Int,
    sheetHeight: Int,
    rows: Int,
    cols: Int,
    gutterPx: Int = 0,
    marginPx: Int = 0,
): List<AtlasCellRect> {
    if (sheetWidth <= 0 || sheetHeight <= 0 || rows <= 0 || cols <= 0) {
        return emptyList()
    }
    val safeGutter = gutterPx.coerceAtLeast(0)
    val safeMargin = marginPx.coerceAtLeast(0)
    val usableWidth = sheetWidth - (2 * safeMargin) - ((cols - 1) * safeGutter)
    val usableHeight = sheetHeight - (2 * safeMargin) - ((rows - 1) * safeGutter)
    if (usableWidth <= 0 || usableHeight <= 0) {
        return emptyList()
    }
    val cellW = usableWidth / cols
    val cellH = usableHeight / rows
    if (cellW <= 0 || cellH <= 0) {
        return emptyList()
    }

    val rects = ArrayList<AtlasCellRect>(rows * cols)
    for (r in 0 until rows) {
        for (c in 0 until cols) {
            val left = safeMargin + c * (cellW + safeGutter)
            val top = safeMargin + r * (cellH + safeGutter)
            if (left + cellW <= sheetWidth && top + cellH <= sheetHeight) {
                rects.add(
                    AtlasCellRect(
                        row = r,
                        col = c,
                        left = left,
                        top = top,
                        width = cellW,
                        height = cellH,
                    ),
                )
            }
        }
    }
    return rects
}

/**
 * Slices a dropped PNG sprite-sheet [Bitmap] into individual cell bitmaps in row-major order.
 */
fun sliceAtlasBitmap(
    source: Bitmap,
    rows: Int,
    cols: Int,
    gutterPx: Int = 0,
    marginPx: Int = 0,
): List<Bitmap> {
    val rects = computeAtlasCellRects(
        sheetWidth = source.width,
        sheetHeight = source.height,
        rows = rows,
        cols = cols,
        gutterPx = gutterPx,
        marginPx = marginPx,
    )
    return rects.map { rect ->
        Bitmap.createBitmap(source, rect.left, rect.top, rect.width, rect.height)
    }
}
