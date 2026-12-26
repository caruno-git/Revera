/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import app.revera.desktop.contracts.DesktopLyricLine
import app.revera.desktop.contracts.DesktopLyricWord
import app.revera.desktop.contracts.DesktopLyrics
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure-JVM TTML parser using [DocumentBuilderFactory] with XXE and DOCTYPE declarations disabled.
 * Supports word spans, backing vocals (`ttm:role="x-bg"`), duet agents (`ttm:agent`), inline
 * `x-translation` / `x-roman` spans, and `<head>` translation / transliteration tables.
 */
internal object DesktopTtmlParser {
    private val WHITESPACE = Regex("\\s+")

    private val TTML_FACTORY: DocumentBuilderFactory by lazy {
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

    fun parse(xml: String, trackKey: String = ""): DesktopLyrics? {
        if (xml.isBlank()) return null
        if (xml.contains("<!DOCTYPE", ignoreCase = true) || xml.contains("<!ENTITY", ignoreCase = true)) {
            return null
        }
        val doc = runCatching {
            TTML_FACTORY.newDocumentBuilder().parse(InputSource(StringReader(xml)))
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
        val lines = ArrayList<DesktopLyricLine>()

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
        val synced = lines.size <= 1 || lines.any { line ->
            line.startMs > 0L || (line.endMs != null && line.endMs > 0L) || line.words.any { it.startMs > 0L }
        }
        val hasTranslation = lines.any { it.translation != null }
        return DesktopLyrics(
            trackKey = trackKey,
            provider = "TTML",
            synced = synced,
            wordSynced = synced && lines.any { it.words.isNotEmpty() },
            lines = lines,
            translationLanguage = if (hasTranslation) translationLanguage else null,
        )
    }

    private fun collectHeadTexts(container: Element, target: MutableMap<String, String>) {
        val children = container.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child.nodeType != Node.ELEMENT_NODE) continue
            val el = child as Element
            if (localTagName(el) == "text") {
                val forKey = el.getAttribute("for").ifBlank { null } ?: continue
                val text = collectPlainWithoutRolePrefix(el).replace(WHITESPACE, " ").trim()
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
                    val role = el.getAttribute("ttm:role")
                    if (!role.startsWith("x-")) {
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
    ): DesktopLyricLine? {
        val lineStart = DesktopLyricsMatch.parseClockMs(p.getAttribute("begin").ifBlank { null })
        if (lineStart < 0L) return null
        val lineEnd = DesktopLyricsMatch.parseClockMs(p.getAttribute("end").ifBlank { null }).takeIf { it >= 0L }
        val key = lineKeyAttr(p)
        val voice = DesktopLyricsMatch.voiceOf(p.getAttribute("ttm:agent").ifBlank { null })

        val fgWords = ArrayList<DesktopLyricWord>()
        val fgPlain = StringBuilder()
        val bgWords = ArrayList<DesktopLyricWord>()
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
                                val ws = DesktopLyricsMatch.parseClockMs(el.getAttribute("begin").ifBlank { null })
                                val we = DesktopLyricsMatch.parseClockMs(el.getAttribute("end").ifBlank { null })
                                val spanText = el.textContent.orEmpty()
                                fgPlain.append(spanText)
                                if (ws >= 0L) {
                                    fgWords.add(DesktopLyricWord(ws, we.takeIf { it >= 0L }, spanText))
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

        var text = fgPlain.toString().replace(WHITESPACE, " ").trim()
        var words: List<DesktopLyricWord> = fgWords
        var backText = DesktopLyricsMatch.backingText(bgPlain.toString())
        if (text.isEmpty() && backText != null) {
            text = backText
            words = bgWords
            backText = null
        }
        if (text.isEmpty()) return null

        val rawTr = inlineTr.toString().replace(WHITESPACE, " ").trim().ifEmpty { null } ?: key?.let(headTranslation::get)
        val rawRo = inlineRo.toString().replace(WHITESPACE, " ").trim().ifEmpty { null } ?: key?.let(headRoman::get)
        val textKey = DesktopLyricsMatch.key(text)

        return DesktopLyricLine(
            startMs = lineStart,
            endMs = lineEnd,
            text = text,
            words = words,
            translation = rawTr?.takeIf { DesktopLyricsMatch.key(it) != textKey },
            romanization = rawRo?.takeIf { DesktopLyricsMatch.key(it) != textKey },
            voice = voice,
            background = backText,
        )
    }

    private fun collectBackingSpan(
        span: Element,
        bgWords: MutableList<DesktopLyricWord>,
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
                        val ws = DesktopLyricsMatch.parseClockMs(el.getAttribute("begin").ifBlank { null })
                        val we = DesktopLyricsMatch.parseClockMs(el.getAttribute("end").ifBlank { null })
                        if (ws >= 0L) {
                            bgWords.add(DesktopLyricWord(ws, we.takeIf { it >= 0L }, txt))
                        }
                    }
                }
            }
        }
        if (bgWords.size == beforeCount && localPlain.isNotBlank()) {
            val spanBegin = DesktopLyricsMatch.parseClockMs(span.getAttribute("begin").ifBlank { null })
            val spanEnd = DesktopLyricsMatch.parseClockMs(span.getAttribute("end").ifBlank { null })
            if (spanBegin >= 0L) {
                bgWords.add(DesktopLyricWord(spanBegin, spanEnd.takeIf { it >= 0L }, localPlain.toString()))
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
}
