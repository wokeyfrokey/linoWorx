package com.worx.render

import android.graphics.Path
import android.util.LongSparseArray
import com.worx.contracts.BinaryPathDto
import com.worx.contracts.PathVerb

/**
 * Reusable Android [Path] cache keyed by `nodeId` that decodes [BinaryPathDto] only when
 * `geomRev` mismatches the cached geometry revision.
 */
class BinaryPathCache {
    class CachedPath(
        val path: Path,
        var geomRev: Long,
    )

    private val entries = LongSparseArray<CachedPath>()
    private val pathConsumer = ReusablePathConsumer()

    var cacheHits: Long = 0L
        private set

    var cacheMisses: Long = 0L
        private set

    val size: Int
        get() = entries.size()

    fun getOrDecode(dto: BinaryPathDto): Path {
        val existing = entries.get(dto.nodeId)
        if (existing != null && !needsDecode(existing.geomRev, dto.geomRev)) {
            cacheHits++
            return existing.path
        }

        cacheMisses++
        val targetPath = existing?.path?.apply { rewind() } ?: Path()
        pathConsumer.target = targetPath
        val decoded = decodePathOps(dto, pathConsumer)
        pathConsumer.target = null
        if (!decoded) {
            targetPath.rewind()
        }

        if (existing != null) {
            existing.geomRev = dto.geomRev
        } else {
            entries.put(dto.nodeId, CachedPath(targetPath, dto.geomRev))
        }
        return targetPath
    }

    fun evict(nodeId: Long) {
        entries.remove(nodeId)
    }

    fun evictAll() {
        entries.clear()
    }

    fun resetCounters() {
        cacheHits = 0L
        cacheMisses = 0L
    }

    private class ReusablePathConsumer : PathOpConsumer {
        var target: Path? = null

        override fun moveTo(x: Float, y: Float) {
            target?.moveTo(x, y)
        }

        override fun lineTo(x: Float, y: Float) {
            target?.lineTo(x, y)
        }

        override fun quadTo(cx: Float, cy: Float, x: Float, y: Float) {
            target?.quadTo(cx, cy, x, y)
        }

        override fun cubicTo(
            c1x: Float,
            c1y: Float,
            c2x: Float,
            c2y: Float,
            x: Float,
            y: Float,
        ) {
            target?.cubicTo(c1x, c1y, c2x, c2y, x, y)
        }

        override fun close() {
            target?.close()
        }
    }

    /**
     * Consumer receiving decoded binary path operations without depending on Android stubs.
     */
    interface PathOpConsumer {
        fun moveTo(x: Float, y: Float)
        fun lineTo(x: Float, y: Float)
        fun quadTo(cx: Float, cy: Float, x: Float, y: Float)
        fun cubicTo(
            c1x: Float,
            c1y: Float,
            c2x: Float,
            c2y: Float,
            x: Float,
            y: Float,
        )
        fun close()
    }

    companion object {
        /**
         * Pure-JVM cache miss check for `geomRev` comparisons.
         */
        fun needsDecode(cachedGeomRev: Long?, incomingGeomRev: Long): Boolean =
            cachedGeomRev == null || cachedGeomRev != incomingGeomRev

        /**
         * Pure-JVM decoder for [BinaryPathDto] verb/coordinate streams.
         * Returns `false` if an unknown verb or truncated coordinate slice is encountered.
         */
        fun decodePathOps(dto: BinaryPathDto, consumer: PathOpConsumer): Boolean {
            val verbs = dto.verbs
            val coords = dto.coords
            var coordIndex = 0
            for (v in verbs.indices) {
                when (verbs[v]) {
                    PathVerb.MOVE_TO -> {
                        if (coordIndex + 2 > coords.size) return false
                        consumer.moveTo(coords[coordIndex], coords[coordIndex + 1])
                        coordIndex += 2
                    }

                    PathVerb.LINE_TO -> {
                        if (coordIndex + 2 > coords.size) return false
                        consumer.lineTo(coords[coordIndex], coords[coordIndex + 1])
                        coordIndex += 2
                    }

                    PathVerb.QUAD_TO -> {
                        if (coordIndex + 4 > coords.size) return false
                        consumer.quadTo(
                            coords[coordIndex],
                            coords[coordIndex + 1],
                            coords[coordIndex + 2],
                            coords[coordIndex + 3],
                        )
                        coordIndex += 4
                    }

                    PathVerb.CUBIC_TO -> {
                        if (coordIndex + 6 > coords.size) return false
                        consumer.cubicTo(
                            coords[coordIndex],
                            coords[coordIndex + 1],
                            coords[coordIndex + 2],
                            coords[coordIndex + 3],
                            coords[coordIndex + 4],
                            coords[coordIndex + 5],
                        )
                        coordIndex += 6
                    }

                    PathVerb.CLOSE -> consumer.close()
                    else -> return false
                }
            }
            return true
        }
    }
}
