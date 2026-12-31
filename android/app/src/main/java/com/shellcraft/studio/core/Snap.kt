package com.shellcraft.studio.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

// Snapping a dragged picture to the insert's lines. The Windows app's is in ui/js/geo.js.

/** Where a picture's middle ([mid]) and its sides ([edge]) can snap to, along one axis. */
class Lines(val mid: List<Double>, val edge: List<Double>)

class SnapLines(val x: Lines, val y: Lines)

/** The snapped centre, and the lines that were met (null: none along that axis). */
class Snapped(val cx: Double, val cy: Double, val x: Double?, val y: Double?)

/** Half the width and height a placed picture takes up, its rotation included. */
fun halfExtent(w: Int, h: Int, pl: Placement): Pt {
    val t = Math.toRadians(pl.rotation)
    val c = abs(cos(t))
    val s = abs(sin(t))
    return Pt((w * c + h * s) * pl.scale / 2, (w * s + h * c) * pl.scale / 2)
}

fun snapLines(doc: Document, piece: Piece): SnapLines {
    val s = doc.shapes
    val area = doc.pieceArea(piece)
    val mids = mutableListOf(area)
    val edges = mutableListOf(area)
    if (piece == Piece.Panel) {
        if (doc.options.bleed > 0) edges += s.outline
        for (b in listOfNotNull(s.screen, s.wheel?.bbox())) { mids += b; edges += b }
    } else if (doc.options.bleed > 0) edges += area.offset(-doc.options.bleed)
    return SnapLines(Lines(mids.map { it.cx }, edges.flatMap { listOf(it.x, it.x + it.w) }), Lines(mids.map { it.cy }, edges.flatMap { listOf(it.y, it.y + it.h) }))
}

/** Nudge a picture's centre onto the nearest lines within [tol] mm. */
fun snapTo(centre: Pt, half: Pt, lines: SnapLines, tol: Double): Snapped {
    fun axis(c: Double, h: Double, l: Lines): Pair<Double, Double?> {
        var best = 0.0
        var met: Double? = null
        fun consider(at: Double, own: Double) {
            val d = at - own
            if (abs(d) <= tol && (met == null || abs(d) < abs(best) - 1e-9)) { best = d; met = at }
        }
        for (at in l.mid) consider(at, c)
        for (at in l.edge) { consider(at, c - h); consider(at, c + h) }
        return c + best to met
    }
    val (x, mx) = axis(centre.x, half.x, lines.x)
    val (y, my) = axis(centre.y, half.y, lines.y)
    return Snapped(x, y, mx, my)
}
