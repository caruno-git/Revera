/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.catalog.shared

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure-JVM TTML XML parser using JDK [DocumentBuilderFactory] with XXE and DOCTYPE disabled.
 * Works identically on Android API 26+ and Desktop JVM 17 without `android.util.Xml`.
 */
internal object SharedTtmlParser {
    private val WHITESPACE = Regex("\\s+")
    private val xmlLock = Any()

    private val ttmlFactory: DocumentBuilderFactory by lazy {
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

    private val silentErrorHandler = object : ErrorHandler {
        override fun warning(exception: SAXParseException) {
            // Silence XML parser stderr logging on non-fatal warnings.
        }

        override fun error(exception: SAXParseException) {
            throw exception
        }

        override fun fatalError(exception: SAXParseException) {
            throw exception
        }
    }

    /**
     * Parses Apple Music / AMLL / BetterLyrics / lrc.red TTML XML into [ParsedTtmlLyrics].
     * Supports word spans, `ttm:role="x-bg"` backing vocals, `ttm:agent` voices, inline
     * `x-translation` / `x-roman` spans, and `<head>` translation / transliteration tables.
     */
    fun parse(xml: String): ParsedTtmlLyrics? {
        val cleaned = xml.removePrefix("\uFEFF")
        if (cleaned.isBlank()) return null
        if (cleaned.contains("<!DOCTYPE", ignoreCase = true) || cleaned.contains("<!ENTITY", ignoreCase = true)) {
            return null
        }
        val doc = runCatching {
            val builder = synchronized(xmlLock) { ttmlFactory.newDocumentBuilder() }
            builder.setErrorHandler(silentErrorHandler)
            builder.parse(InputSource(StringReader(cleaned)))
        }.getOrNull() ?: return null
        val root = doc.documentElement ?: return null

        val headTranslation = HashMap<String, String>()
        val headRoman = HashMap<String, String>()
        var translationLanguage: String? = null
        var seenHeadTr = false
        var seenHeadRo = false

        fun extractHead(node: Node) {
            if (node.nodeType == Node.ELEMENT_NODE) {
                val el = node as Element
                val name = localTagName(el)
                if (name == "body") return
                if (name == "translation" && !seenHeadTr) {
                    seenHeadTr = true
                    translationLanguage = el.getAttribute("xml:lang").ifBlank { null }
                    collectHeadTexts(el, headTranslation)
                    return
                }
                if (name == "transliteration" && !seenHeadRo) {
                    seenHeadRo = true
                    collectHeadTexts(el, headRoman)
                    return
                }
            }
            val children = node.childNodes
            for (i in 0 until children.length) {
                extractHead(children.item(i))
            }
        }

        extractHead(root)

        val bodyElement = findFirstElement(root, "body") ?: return null
        val lines = ArrayList<ParsedLyricLine>()

        fun walkBody(node: Node) {
            if (node.nodeType == Node.ELEMENT_NODE) {
                val el = node as Element
                if (localTagName(el) == "p") {
                    parseParagraph(el, headTranslation, headRoman) { lang ->
                        if (translationLanguage == null && lang != null) {
                            translationLanguage = lang
                        }
                    }?.let { lines.add(it) }
                    return
                }
            }
            val children = node.childNodes
            for (i in 0 until children.length) {
                walkBody(children.item(i))
            }
        }

        walkBody(bodyElement)
        if (lines.isEmpty()) return null
        val resolvedLang = translationLanguage.takeIf { lines.any { line -> line.translation != null } }
        return ParsedTtmlLyrics(lines = lines, translationLanguage = resolvedLang)
    }

    private fun collectHeadTexts(container: Element, target: MutableMap<String, String>) {
        val children = container.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child.nodeType != Node.ELEMENT_NODE) continue
            val el = child as Element
            if (localTagName(el) == "text") {
                val forKey = el.getAttribute("for").ifBlank { null } ?: continue
                val text = tidyWhitespace(collectPlainWithoutRolePrefix(el))
                if (text.isNotEmpty()) {
                    target[forKey] = text
                }
            } else {
                collectHeadTexts(el, target)
            }
        }
    }

    private fun collectPlainWithoutRolePrefix(node: Node): String {
        val sb = StringBuilder()
        val children = node.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            when (child.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> sb.append(child.nodeValue.orEmpty())
                Node.ELEMENT_NODE -> {
                    val el = child as Element
                    if (!el.getAttribute("ttm:role").startsWith("x-")) {
                        sb.append(collectPlainWithoutRolePrefix(el))
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun parseParagraph(
        p: Element,
        headTranslation: Map<String, String>,
        headRoman: Map<String, String>,
        onTranslationLang: (String?) -> Unit,
    ): ParsedLyricLine? {
        val lineStart = SharedLyricsParser.parseClockMs(p.getAttribute("begin").ifBlank { null })
        if (lineStart < 0L) return null
        val lineEnd = SharedLyricsParser.parseClockMs(p.getAttribute("end").ifBlank { null }).takeIf { it >= 0L }
        val key = lineKeyAttr(p)
        val voice = SharedLyricsParser.voiceOf(p.getAttribute("ttm:agent").ifBlank { null })

        val fgWords = ArrayList<ParsedLyricWord>()
        val fgPlain = StringBuilder()
        val bgWords = ArrayList<ParsedLyricWord>()
        val bgPlain = StringBuilder()
        val inlineTr = StringBuilder()
        val inlineRo = StringBuilder()

        fun walkChildren(parent: Node) {
            val children = parent.childNodes
            for (i in 0 until children.length) {
                val child = children.item(i)
                when (child.nodeType) {
                    Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                        val txt = child.nodeValue.orEmpty()
                        fgPlain.append(txt)
                        if (fgWords.isNotEmpty()) {
                            val lastIdx = fgWords.lastIndex
                            fgWords[lastIdx] = fgWords[lastIdx].copy(text = fgWords[lastIdx].text + txt)
                        }
                    }
                    Node.ELEMENT_NODE -> {
                        val el = child as Element
                        val role = el.getAttribute("ttm:role").ifBlank { null }
                        when {
                            role == "x-bg" -> collectBackingSpan(el, bgWords, bgPlain)
                            role == "x-translation" -> {
                                onTranslationLang(el.getAttribute("xml:lang").ifBlank { null })
                                inlineTr.append(el.textContent.orEmpty())
                            }
                            role == "x-roman" -> inlineRo.append(el.textContent.orEmpty())
                            role != null && role.startsWith("x-") -> Unit
                            localTagName(el) == "span" -> {
                                val ws = SharedLyricsParser.parseClockMs(el.getAttribute("begin").ifBlank { null })
                                val we = SharedLyricsParser.parseClockMs(el.getAttribute("end").ifBlank { null })
                                val spanText = el.textContent.orEmpty()
                                fgPlain.append(spanText)
                                if (ws >= 0L) {
                                    fgWords.add(ParsedLyricWord(ws, we.takeIf { it >= 0L }, spanText))
                                } else if (fgWords.isNotEmpty()) {
                                    val lastIdx = fgWords.lastIndex
                                    fgWords[lastIdx] = fgWords[lastIdx].copy(text = fgWords[lastIdx].text + spanText)
                                }
                            }
                            else -> walkChildren(el)
                        }
                    }
                }
            }
        }

        walkChildren(p)

        var text = tidyWhitespace(fgPlain)
        var foregroundWords: List<ParsedLyricWord> = fgWords
        var backingWords: List<ParsedLyricWord> = bgWords
        var backText = SharedLyricsParser.backingText(bgPlain.toString())
        if (text.isEmpty() && backText != null) {
            text = backText
            foregroundWords = backingWords
            backingWords = emptyList()
            backText = null
        }
        if (text.isEmpty()) return null

        val rawTr = tidyWhitespace(inlineTr).ifEmpty { null } ?: key?.let(headTranslation::get)
        val rawRo = tidyWhitespace(inlineRo).ifEmpty { null } ?: key?.let(headRoman::get)
        val textKey = SharedLyricsParser.matchKey(text)

        return ParsedLyricLine(
            startMs = lineStart,
            endMs = lineEnd,
            text = text,
            words = foregroundWords,
            translation = rawTr?.takeIf { SharedLyricsParser.matchKey(it) != textKey },
            romanization = rawRo?.takeIf { SharedLyricsParser.matchKey(it) != textKey },
            voice = voice,
            background = backText,
            backgroundWords = backingWords,
        )
    }

    private fun collectBackingSpan(
        span: Element,
        bgWords: MutableList<ParsedLyricWord>,
        bgPlain: StringBuilder,
    ) {
        val beforeCount = bgWords.size
        val localPlain = StringBuilder()
        val children = span.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            when (child.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                    val txt = child.nodeValue.orEmpty()
                    localPlain.append(txt)
                    bgPlain.append(txt)
                    if (bgWords.size > beforeCount) {
                        val lastIdx = bgWords.lastIndex
                        bgWords[lastIdx] = bgWords[lastIdx].copy(text = bgWords[lastIdx].text + txt)
                    }
                }
                Node.ELEMENT_NODE -> {
                    val el = child as Element
                    val txt = el.textContent.orEmpty()
                    localPlain.append(txt)
                    bgPlain.append(txt)
                    if (localTagName(el) == "span") {
                        val ws = SharedLyricsParser.parseClockMs(el.getAttribute("begin").ifBlank { null })
                        val we = SharedLyricsParser.parseClockMs(el.getAttribute("end").ifBlank { null })
                        if (ws >= 0L) {
                            bgWords.add(ParsedLyricWord(ws, we.takeIf { it >= 0L }, txt))
                        } else if (bgWords.size > beforeCount) {
                            val lastIdx = bgWords.lastIndex
                            bgWords[lastIdx] = bgWords[lastIdx].copy(text = bgWords[lastIdx].text + txt)
                        }
                    }
                }
            }
        }
        if (bgWords.size == beforeCount && localPlain.isNotBlank()) {
            val spanBegin = SharedLyricsParser.parseClockMs(span.getAttribute("begin").ifBlank { null })
            val spanEnd = SharedLyricsParser.parseClockMs(span.getAttribute("end").ifBlank { null })
            if (spanBegin >= 0L) {
                bgWords.add(ParsedLyricWord(spanBegin, spanEnd.takeIf { it >= 0L }, localPlain.toString()))
            }
        }
    }

    private fun lineKeyAttr(el: Element): String? {
        val attrs = el.attributes
        for (i in 0 until attrs.length) {
            val attr = attrs.item(i)
            val name = attr.nodeName
            if (name == "key" || name.endsWith(":key")) {
                return attr.nodeValue?.ifBlank { null }
            }
        }
        return null
    }

    private fun localTagName(el: Element): String = el.tagName.substringAfter(':')

    private fun findFirstElement(root: Node, targetName: String): Element? {
        if (root.nodeType == Node.ELEMENT_NODE && localTagName(root as Element) == targetName) {
            return root
        }
        val children = root.childNodes
        for (i in 0 until children.length) {
            findFirstElement(children.item(i), targetName)?.let { return it }
        }
        return null
    }

    private fun tidyWhitespace(text: CharSequence): String = text.toString().replace(WHITESPACE, " ").trim()
}
