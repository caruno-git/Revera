package app.myspoti.extensions

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory

internal fun parseFileTransform(raw: JsonElement?): FileTransform? = raw?.let {
    val t = it as? JsonObject ?: throw ExtensionException("transform: must be an object")
    fun text(k: String) = (t[k] as? JsonPrimitive)?.contentOrNull
    fun number(k: String, default: Int) = if (k !in t) default else {
        text(k)?.toIntOrNull() ?: throw ExtensionException("transform: invalid $k")
    }
    if (text("algorithm") != "blowfish-cbc-pattern") throw ExtensionException("transform: unsupported algorithm")
    FileTransform(
        text("keyHex") ?: "",
        text("ivHex") ?: "",
        number("segmentBytes", 2048),
        number("every", 3),
        number("offset", 0),
    ).checked()
}

/** A public http(s) address, or the hook's error. */
internal fun checkUrl(hook: String, url: String) {
    val scheme = url.substringBefore(':').lowercase()
    if (scheme != "https" && scheme != "http") throw ExtensionException("$hook: the url must be http(s)")
    val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: throw ExtensionException("$hook: not a URL")
    if (ExtensionRuntime.isPrivate(host)) throw ExtensionException("$hook: $host is a local address")
}

private val MPD_FACTORY: DocumentBuilderFactory by lazy {
    DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = false
        isXIncludeAware = false
        isExpandEntityReferences = false
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
    }
}

/**
 * Parses an MPEG-DASH MPD XML document (with XXE/DOCTYPE disabled) and extracts all URLs that
 * must be validated: `<BaseURL>` elements plus `initialization`, `media`, and `sourceURL` attributes.
 */
internal fun extractMpdUrls(mpd: String): List<String> {
    if (mpd.contains("<!DOCTYPE", ignoreCase = true) || mpd.contains("<!ENTITY", ignoreCase = true)) {
        throw ExtensionException("manifest: DOCTYPE and ENTITY declarations are not allowed")
    }
    val doc = runCatching {
        MPD_FACTORY.newDocumentBuilder().parse(InputSource(StringReader(mpd)))
    }.getOrElse { throw ExtensionException("manifest: not a valid MPEG-DASH XML", it) }
    val root = doc.documentElement
    if (root == null || root.tagName.substringAfter(':') != "MPD") {
        throw ExtensionException("manifest: root element is not MPD")
    }
    val baseUrls = mutableListOf<String>()
    val attrUrls = mutableListOf<String>()
    fun walk(node: Node) {
        if (node.nodeType == Node.ELEMENT_NODE) {
            val el = node as Element
            if (el.tagName.substringAfter(':') == "BaseURL") {
                val text = el.textContent?.trim().orEmpty()
                if (text.isNotEmpty()) baseUrls += text
            }
            val attrs = el.attributes
            for (i in 0 until attrs.length) {
                val a = attrs.item(i)
                val attrName = a.nodeName.substringAfter(':')
                if (attrName == "initialization" || attrName == "media" || attrName == "sourceURL") {
                    val v = a.nodeValue?.trim().orEmpty()
                    if (v.isNotEmpty()) attrUrls += v
                }
            }
        }
        val children = node.childNodes
        for (i in 0 until children.length) walk(children.item(i))
    }
    walk(root)
    val out = mutableListOf<String>()
    out += baseUrls
    for (u in attrUrls) {
        val hasScheme = u.startsWith("//") || u.indexOf(':').let { idx -> idx > 0 && u.indexOf('/').let { sl -> sl < 0 || idx < sl } }
        if (hasScheme || baseUrls.isEmpty()) out += u
    }
    return out
}

/** Headers an extension may not set on a media request (the app or the transport sets them). */
private val MEDIA_FORBIDDEN_HEADERS = setOf(
    "host", "content-length", "connection", "cookie", "set-cookie",
    "transfer-encoding", "proxy-authorization", "upgrade", "x-forwarded-for",
)

/** At most 20 headers, without the ones the app sets itself, values of at most 2000 characters on one line. */
internal fun headersOf(e: JsonElement?): Map<String, String> =
    (e as? JsonObject)?.entries?.take(20)?.associate { (k, v) ->
        k to ((v as? JsonPrimitive)?.contentOrNull ?: v.toString())
    }?.filter { (k, v) ->
        k.lowercase() !in MEDIA_FORBIDDEN_HEADERS &&
            k.length <= 64 &&
            v.length <= 2_000 &&
            k.none { it.isISOControl() || it == ':' } &&
            v.none { it == '\r' || it == '\n' }
    }.orEmpty()
