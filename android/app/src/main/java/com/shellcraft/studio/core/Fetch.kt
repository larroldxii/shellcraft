package com.shellcraft.studio.core

import android.graphics.BitmapFactory
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

// Pictures from web links. A link can be:
// - the picture itself (https://…/photo.jpg),
// - a web page that shows one: most sites name their main picture for link previews (og:image,
//   twitter:image), and that's the one downloaded,
// - an image-search result that carries the picture's address (Google's imgurl, Bing's mediaurl),
// - a data: URL (what a browser copies for some pictures).

/** Bigger downloads are refused (a 50-megapixel JPEG is about 20 MB). */
private const val MAX_BYTES = 60 * 1024 * 1024
/** How much of a web page is searched for its picture. */
private const val MAX_PAGE = 3 * 1024 * 1024
private const val MAX_NAME = 60

/** [name] is for the layer: the page's title, or the picture's file name. */
class Fetched(val bytes: ByteArray, val name: String, val source: String)

private class Got(val bytes: ByteArray, val kind: String, val at: URL)

/** Download the picture a link points to. Call it off the main thread. */
fun fetchPicture(text: String): Fetched {
    val link = cleanLink(text)
    if (link.isEmpty()) throw IOException("Paste a link to a picture first")
    if (link.startsWith("data:", ignoreCase = true)) return dataUrl(link)
    val url = parseLink(link).let { unwrapSearch(it) ?: it }
    val got = get(url)
    if (isPicture(got.bytes)) return Fetched(got.bytes, nameFromUrl(got.at), got.at.toString())
    if (!isHtml(got)) throw notPicture(got.kind, got.bytes)
    // A web page: download the picture it names.
    val page = String(got.bytes, 0, minOf(got.bytes.size, MAX_PAGE))
    val found = pageImages(page, got.at)
    if (found.isEmpty()) throw IOException("That page doesn't name a picture. Open the picture itself, copy its link and use that")
    val title = pageTitle(page)
    var last: IOException? = null
    for (img in found.take(3)) try {
        val g = get(img)
        if (isPicture(g.bytes)) return Fetched(g.bytes, title ?: nameFromUrl(g.at), g.at.toString())
        last = notPicture(g.kind, g.bytes)
    } catch (e: IOException) {
        last = e
    }
    throw last ?: IOException("That page's picture couldn't be downloaded")
}

private fun isPicture(b: ByteArray): Boolean {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(b, 0, b.size, o)
    val head = String(b, 0, minOf(4, b.size), Charsets.ISO_8859_1)
    return o.outWidth > 0 || head == "II*\u0000" || head == "MM\u0000*"
}

// ---------- the link ----------

/** The first real line, without the quotes or angle brackets it may have been copied with. */
internal fun cleanLink(s: String) =
    s.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }.orEmpty().trim('"', '\'', '<', '>').trim()

internal fun parseLink(link: String): URL {
    fun bad() = IOException("That doesn't look like a web link (it should start with https://)")
    val full = when { "://" in link -> link; link.startsWith("//") -> "https:$link"; else -> "https://$link" }
    val scheme = full.substringBefore("://").lowercase()
    if (scheme != "http" && scheme != "https") throw IOException("Only web links (http or https) can be added, not $scheme: links")
    if (full.any { it.isWhitespace() }) throw bad()
    val url = try { URL(full) } catch (e: MalformedURLException) { throw bad() }
    if (url.host.isNullOrEmpty() || !(url.host.contains('.') || url.host.contains(':') || url.host == "localhost")) throw bad()
    return url
}

/** An image-search result page carries the picture's own address: use that instead. */
internal fun unwrapSearch(url: URL): URL? {
    val keys = mutableSetOf("imgurl", "mediaurl", "img_url", "iai")
    if ("google." in url.host.lowercase() && url.path == "/url") keys += listOf("url", "q")
    return url.query.orEmpty().split('&').map { it.substringBefore('=') to percentDecode(it.substringAfter('=', "").replace('+', ' ')) }
        .firstNotNullOfOrNull { (k, v) -> if (k in keys && v.startsWith("http")) runCatching { parseLink(v) }.getOrNull() else null }
}

private fun dataUrl(link: String): Fetched {
    val comma = link.indexOf(',')
    if (comma < 0) throw IOException("That data: link is incomplete")
    val head = link.substring(5, comma)
    val body = percentDecodeBytes(link.substring(comma + 1))
    val bytes = if (head.endsWith(";base64", ignoreCase = true)) {
        val std = String(body, Charsets.ISO_8859_1).replace('-', '+').replace('_', '/')
        try { Base64.decode(std, Base64.DEFAULT) } catch (e: IllegalArgumentException) { throw IOException("That data: link is damaged") }
    } else body
    if (!isPicture(bytes)) throw notPicture(head.substringBefore(';'), bytes)
    return Fetched(bytes, "Pasted picture", "")
}

// ---------- downloading ----------

private fun get(first: URL): Got {
    var url = first
    repeat(10) {
        val host = url.host.removePrefix("www.")
        val c = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = false // followed here, so http -> https works too
            setRequestProperty("User-Agent", "Shellcraft (+https://github.com/larroldxii/shellcraft)")
            // No AVIF: some image hosts pick the format from this, and not every phone opens those.
            setRequestProperty("Accept", "image/png,image/jpeg,image/webp,image/gif,image/bmp,image/tiff,image/*;q=0.8,text/html;q=0.7,*/*;q=0.5")
        }
        try {
            val code = c.responseCode
            if (code in 300..399 && c.getHeaderField("Location") != null) {
                url = join(url, c.getHeaderField("Location")) ?: throw IOException("$host sent a broken redirect")
                return@repeat
            }
            if (code !in 200..299) {
                val hint = when (code) {
                    401, 403 -> ". The site doesn't let apps download it: save the picture from your browser and add the file instead"
                    404, 410 -> ". The link may be old or mistyped"
                    429 -> ". Too many requests: try again in a minute"
                    else -> ""
                }
                throw IOException("$host answered $code ${c.responseMessage.orEmpty()}".trim() + hint)
            }
            val out = ByteArrayOutputStream()
            c.inputStream.use { src ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw IOException("That picture is too large (over ${MAX_BYTES shr 20} MB)")
                }
            }
            return Got(out.toByteArray(), c.contentType.orEmpty().lowercase(), url)
        } catch (e: SocketTimeoutException) {
            throw IOException("$host took too long to answer")
        } catch (e: UnknownHostException) {
            throw IOException("Couldn't reach $host. Check the link and the internet connection")
        } catch (e: ConnectException) {
            throw IOException("Couldn't reach $host. Check the link and the internet connection")
        } catch (e: SSLException) {
            throw IOException("Couldn't download from $host (its secure connection failed)")
        } finally {
            c.disconnect()
        }
    }
    throw IOException("${first.host} kept redirecting the link")
}

private fun notPicture(contentType: String, bytes: ByteArray): IOException {
    val kind = contentType.substringBefore(';').trim()
    val head = String(bytes, 0, minOf(bytes.size, 512), Charsets.ISO_8859_1)
    return IOException(when {
        kind == "image/svg+xml" || "<svg" in head -> "SVG drawings can't be added: use a PNG or JPEG version"
        kind.startsWith("image/") -> "That $kind picture can't be opened (use PNG, JPEG, WebP, BMP, GIF or TIFF)"
        kind.isEmpty() -> "That link isn't a picture"
        else -> "That link isn't a picture (it's $kind)"
    })
}

// ---------- web pages ----------

private fun isHtml(g: Got): Boolean {
    if ("html" in g.kind) return true
    val head = String(g.bytes, 0, minOf(g.bytes.size, 1024)).trimStart('\uFEFF', ' ', '\n', '\r', '\t').lowercase()
    return head.startsWith("<!doctype html") || head.startsWith("<html") || "<head" in head
}

private val TAG = Regex("<(meta|link)[\\s/]([^>]*)>", RegexOption.IGNORE_CASE)
private val ATTR = Regex("""([^\s=/"']+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""")

private fun tags(page: String, name: String) = TAG.findAll(page).filter { it.groupValues[1].equals(name, ignoreCase = true) }.map { t ->
    ATTR.findAll(t.groupValues[2]).associate { a -> a.groupValues[1].lowercase() to (a.groupValues[2] + a.groupValues[3] + a.groupValues[4]) }
}

private fun join(base: URL, ref: String): URL? =
    runCatching { URL(base, ref.trim().replace(" ", "%20")) }.getOrNull()?.takeIf { it.protocol == "http" || it.protocol == "https" }

/** The pictures a page names for link previews, best first. */
internal fun pageImages(page: String, base: URL): List<URL> {
    val found = ArrayList<Pair<Int, String>>()
    for (a in tags(page, "meta")) {
        val rank = when ((a["property"] ?: a["name"] ?: a["itemprop"]).orEmpty().lowercase()) {
            "og:image:secure_url" -> 0
            "og:image", "og:image:url" -> 1
            "twitter:image", "twitter:image:src" -> 2
            "image", "thumbnailurl" -> 3
            else -> continue
        }
        a["content"]?.takeIf { it.isNotBlank() }?.let { found += rank to it }
    }
    for (a in tags(page, "link")) if (a["rel"].equals("image_src", ignoreCase = true)) a["href"]?.let { found += 4 to it }
    return found.sortedBy { it.first }.mapNotNull { join(base, unescapeHtml(it.second)) }.distinctBy { it.toString() }
}

/** The page's title (og:title, else <title>), shortened, for the layer's name. */
internal fun pageTitle(page: String): String? {
    val raw = tags(page, "meta").firstOrNull { (it["property"] ?: it["name"]).equals("og:title", ignoreCase = true) }?.get("content")
        ?: Regex("<title[^>]*>([\\s\\S]*?)</title", RegexOption.IGNORE_CASE).find(page)?.groupValues?.get(1)
    return raw?.let { unescapeHtml(it).trim().replace(Regex("\\s+"), " ") }?.takeIf { it.isNotEmpty() }?.let(::shorten)
}

/** HTML character references (&amp;, &#39;, &#x2F;…) in attribute values and titles. */
internal fun unescapeHtml(s: String) = Regex("&(#[xX]?[0-9a-fA-F]+|amp|lt|gt|quot|apos|nbsp);").replace(s) { m ->
    val n = m.groupValues[1]
    val code = when {
        n.startsWith("#x", ignoreCase = true) -> n.drop(2).toIntOrNull(16)
        n.startsWith("#") -> n.drop(1).toIntOrNull()
        else -> mapOf("amp" to '&', "lt" to '<', "gt" to '>', "quot" to '"', "apos" to '\'', "nbsp" to ' ')[n]?.code
    }
    if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else m.value
}

// ---------- names ----------

/** The file's name without its extension ("cat" for …/cat.jpg?w=800), else the site's name. */
internal fun nameFromUrl(u: URL): String {
    val file = percentDecode(u.path.split('/').lastOrNull { it.isNotEmpty() }.orEmpty())
    val dot = file.lastIndexOf('.')
    return shorten((if (dot > 0) file.substring(0, dot) else file).trim().ifEmpty { u.host.removePrefix("www.") })
}

private fun shorten(s: String) = if (s.length <= MAX_NAME) s else s.take(MAX_NAME - 1).trimEnd() + "…"

private fun percentDecode(s: String) = String(percentDecodeBytes(s))

private fun percentDecodeBytes(s: String): ByteArray {
    val b = s.toByteArray()
    val out = ByteArrayOutputStream(b.size)
    var i = 0
    while (i < b.size) {
        val v = if (b[i] == '%'.code.toByte() && i + 2 < b.size) String(b, i + 1, 2, Charsets.ISO_8859_1).toIntOrNull(16) else null
        if (v != null) { out.write(v); i += 3 } else out.write(b[i++].toInt())
    }
    return out.toByteArray()
}
