package com.shellcraft.studio.core

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

// Project files: `.shellcraft` and `.ipodinsert` (the earlier Python version), shared with the Windows app.
//
// Version 5 embeds every picture once, as its original file, so a project keeps working when the photos are
// moved and opens on any device. Versions 1-4 stored pictures by path on a computer, and only AI cut-outs
// inside the file; they still open, and their other pictures are reported missing.

const val PROJECT_VERSION = 5

/** The parts of a project that are about the app rather than the design. */
data class Extras(
    val preset: String,
    val selected: Map<Piece, Int>,
    val active: Piece,
    val look: String,
    val wheelColor: String,
    val print: PrintOptions,
    val pngDpi: Int,
    val svgArt: Boolean,
) {
    fun toJson() = linkedMapOf<String, Any?>(
        "preset" to preset, "selected" to Piece.entries.associate { it.key to (selected[it] ?: -1) }, "active" to active.key,
        "preview" to mapOf("look" to look, "wheel_color" to wheelColor), "print" to print.toJson(), "png_dpi" to pngDpi, "svg_art" to svgArt,
    )
}

class Loaded(
    val doc: Document,
    /** The project's app settings, as they were in the file. */
    val extras: Map<String, Any?>,
    /** Pictures that couldn't be found (by path or name). */
    val missing: List<String>,
)

/** The document part of a project, given its layers' pictures. */
fun documentFromJson(data: Map<String, Any?>, stacks: Map<Piece, List<Layer>>): Document {
    if ("geometry" !in data) throw IOException("This isn't a Shellcraft project")
    val geometry = Geometry.fromJson(data["geometry"].obj()) ?: throw IOException("The project's geometry is unreadable")
    return Document(
        geometry = geometry,
        // Projects from before the frame option used the full shell width.
        options = FitOptions.fromJson(data["options"].obj(), lowerFit = LowerFit.Shell),
        stacks = Piece.entries.associateWith { stacks[it].orEmpty() },
        fillBackground = data.bool("fill_background", false),
        background = data.str("background", "#ffffff"),
        artOpacity = data.num("art_opacity", 1.0),
    )
}

fun layerFromJson(m: Map<String, Any?>, image: String) = Layer(
    m.str("name", "Picture"), image, Placement.fromJson(m["placement"].obj()), m.num("opacity", 1.0), m.bool("visible", true),
    Adjust.fromJson(m["adjust"].obj()), (m["text"] as? Map<*, *>)?.let { TextSpec.fromJson(it.obj()) },
)

private fun stem(p: String) = p.substringAfterLast('/').substringAfterLast('\\').substringBeforeLast('.').ifEmpty { "Layer" }

/**
 * Read a project. [find] looks up an old project's picture by its saved and relative path; a phone has none
 * of those files, so the app leaves it out (the tests use it).
 */
fun loadProject(input: InputStream, store: ImageStore, find: (path: String, rel: String) -> File? = { _, _ -> null }): Loaded {
    val temps = ArrayList<File>()
    try {
        val data = try {
            JsonReader(input, setOf("data", "png")) { store.incoming().also { temps += it } }.read().obj()
        } catch (e: IOException) {
            throw IOException("This isn't a Shellcraft project", e)
        }
        documentFromJson(data, emptyMap()) // check it before taking in its pictures
        val missing = ArrayList<String>()
        val stacks = if (data["images"] is Map<*, *>) embedded(data, store, missing) else byPath(data, store, missing, find)
        return Loaded(documentFromJson(data, stacks), data - setOf("geometry", "options", "images", "stacks", "layers"), missing)
    } finally {
        temps.forEach { it.delete() } // whatever the store didn't take over
    }
}

/** Version 5: pictures embedded once, layers refer to them by id. */
private fun embedded(data: Map<String, Any?>, store: ImageStore, missing: MutableList<String>): Map<Piece, List<Layer>> {
    val ids = HashMap<String, String>()
    for ((old, v) in data["images"].obj()) {
        val m = v.obj()
        val name = m.str("name", "Picture")
        val added = (m["data"] as? File)?.let { runCatching { store.add(it, name, m.str("path")) }.getOrNull() }
        if (added != null) ids[old] = added.id else missing += name
    }
    val stacks = data["stacks"].obj()
    return Piece.entries.associateWith { p ->
        stacks[p.key].list().mapNotNull { l ->
            val m = l.obj()
            val id = ids[m.str("image")]
            if (id == null && m.str("image") !in data["images"].obj()) missing += m.str("name", "Picture")
            id?.let { layerFromJson(m, it) }
        }
    }
}

/** Versions 1-4: pictures by path (cut-outs embedded as PNG). */
private fun byPath(data: Map<String, Any?>, store: ImageStore, missing: MutableList<String>, find: (String, String) -> File?): Map<Piece, List<Layer>> {
    val items: Map<Piece, List<Map<String, Any?>>> = when {
        data["stacks"] is Map<*, *> -> Piece.entries.associateWith { p -> data["stacks"].obj()[p.key].list().map { it.obj() } }
        // v3: one list, each layer tagged with the piece it printed on
        data["layers"] is List<*> -> data["layers"].list().map { it.obj() }.groupBy { Piece.of(it["target"] as? String) ?: Piece.Panel }
        // v1/v2: one picture plus an optional centre-button picture
        else -> buildMap {
            fun one(prefix: String) = data.str("${prefix}image_path").takeIf { it.isNotEmpty() }?.let { path ->
                mapOf("name" to stem(path), "path" to path, "relpath" to data.str("${prefix}image_relpath"), "placement" to data["${prefix}placement"])
            }
            one("")?.let { put(Piece.Panel, listOf(it)) }
            one("button_")?.let {
                // v2 stored the button picture relative to the button centre
                val pl = it["placement"].obj()
                val g = data["geometry"].obj()
                val home = pl + mapOf("cx" to pl.num("cx", 0.0) + g.num("wheel_cx", 0.0), "cy" to pl.num("cy", 0.0) + g.num("wheel_cy", 0.0))
                put(Piece.Button, listOf(it + ("placement" to home)))
            }
        }
    }
    return Piece.entries.associateWith { p ->
        items[p].orEmpty().mapNotNull { m ->
            val path = m.str("path")
            val name = m.str("name").ifEmpty { stem(path) }
            val file = find(path, m.str("relpath"))?.let { f -> store.incoming().also { f.copyTo(it, overwrite = true) } } ?: m["png"] as? File
            val img = file?.let { runCatching { store.add(it, name, path) }.getOrNull() }
            if (img == null) missing += path.ifEmpty { name }
            img?.let { layerFromJson(m + ("name" to name), it.id) }
        }
    }
}

/** Write a project with every picture it uses embedded once. */
fun saveProject(doc: Document, store: ImageStore, extras: Extras, out: OutputStream) {
    val images = doc.allLayers.map { it.image }.distinct().associateWith { id ->
        val img = store[id] ?: throw IOException("A picture is missing from the project")
        linkedMapOf("name" to img.name, "path" to img.path, "data" to Embedded(img.file))
    }
    JsonWriter(out).write(linkedMapOf<String, Any?>("app" to "Shellcraft", "version" to PROJECT_VERSION) + extras.toJson() + ("images" to images) + doc.toJson())
}
