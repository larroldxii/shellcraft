package com.shellcraft.studio.core

import java.io.File
import java.io.OutputStream

fun xmlEscape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/**
 * The SVG cut file: cut paths in real millimetres, with an optional artwork layer (made in [temp]). Its canvas
 * matches the PNG export, so both line up when imported at the same position.
 */
fun exportSvg(doc: Document, store: ImageStore, art: Boolean, mirror: Boolean, guideColor: String, artDpi: Double, temp: File, out: OutputStream) {
    val s = doc.shapes
    val bx = s.artBounds(doc.options.bleed)
    fun at(r: RRect) = svgPath(r.copy(x = r.x - bx.x, y = r.y - bx.y))
    fun at(c: Circle) = svgPath(c.copy(cx = c.cx - bx.x, cy = c.cy - bx.y))
    val cut = buildList {
        add("outline" to at(s.outline))
        s.screen?.let { add("screen" to at(it)) }
        s.wheel?.let { add("wheel" to at(it)) }
        s.wheelPiece?.let {
            add("wheel-piece-outer" to at(it.outer))
            if (it.holeD > 0) add("wheel-piece-inner" to at(it.inner))
        }
        s.button?.let { add("centre-button" to at(it)) }
    }
    val w = fmt3(bx.w)
    val h = fmt3(bx.h)
    fun line(t: String) = out.write((t + "\n").toByteArray())
    line("""<?xml version="1.0" encoding="UTF-8"?>""")
    line("""<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="${w}mm" height="${h}mm" viewBox="0 0 $w $h">""")
    line("  <title>${xmlEscape(doc.geometry.name)} insert</title>")
    if (art) {
        temp.outputStream().buffered().use { exportPng(doc, store, artDpi, null, mirror, it) }
        out.write("""  <g id="artwork"><image x="0" y="0" width="$w" height="$h" preserveAspectRatio="none" xlink:href="data:image/png;base64,""".toByteArray())
        base64(temp, out)
        line(""""/></g>""")
        temp.delete()
    }
    val flip = if (mirror) """ transform="matrix(-1 0 0 1 $w 0)"""" else ""
    line("""  <g id="cut" fill="none" stroke="${xmlEscape(guideColor)}" stroke-width="$GUIDE_WIDTH_MM"$flip>""")
    for ((id, d) in cut) line("""    <path id="$id" d="$d"/>""")
    line("  </g>")
    line("</svg>")
}
