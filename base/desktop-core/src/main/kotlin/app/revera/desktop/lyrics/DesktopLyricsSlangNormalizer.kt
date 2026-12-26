/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.lyrics

import java.util.Locale

/**
 * Pre-normalizes modern English music/rap/internet slang, idioms, and informal contractions
 * before sending lines to neural machine translation so expressions like "no cap", "deadass",
 * "drip", "ghosted", "trippin'", "finna", and "in my feelings" translate with their actual
 * meaning instead of broken literal translations ("without a cap", "IV drip", "haunted").
 *
 * Activates only when a batch is confidently identified as English text, leaving non-English
 * songs untouched. Original lyric lines displayed in the UI are never modified.
 */
internal object DesktopLyricsSlangNormalizer {

    private data class Rule(
        val regex: Regex,
        val replacement: String,
    )

    private fun word(pattern: String, replacement: String): Rule =
        Rule(Regex("""(?i)\b(?:$pattern)\b"""), replacement)

    private fun phrase(pattern: String, replacement: String): Rule =
        Rule(Regex("""(?i)(?<![A-Za-z0-9'])(?:$pattern)(?![A-Za-z0-9'])"""), replacement)

    private val ENGLISH_MARKERS = Regex(
        """(?i)\b(?:the|you|your|i'm|im|don't|dont|can't|cant|ain't|aint|and|that|this|with|from|what|when|yeah|know|like|just|never|wanna|gonna|gotta|finna|tryna|boutta|bro|bruh|shawty|shit|fuck)\b""",
    )

    private val MULTI_WORD_RULES: List<Rule> = listOf(
        phrase("no cap|no kizzy|no kiz", "honestly"),
        phrase("all cap|straight cap", "all lies"),
        phrase("stop cappin'?|stop capping", "stop lying"),
        phrase("on god|on my mama|on my momma|on my soul|on gang", "I swear"),
        phrase("for real for real|fr fr", "seriously"),
        phrase("keep it a buck|keep it 100|keep it one hundred", "be completely honest"),
        phrase("don't sleep on me|dont sleep on me", "don't underestimate me"),
        phrase("sleepin'? on me|sleeping on me", "underestimating me"),
        phrase("slept on", "underrated"),
        phrase("living rent free|live rent free|rent free", "constantly"),
        phrase("in my feelings|in your feelings|in her feelings|in his feelings", "feeling emotional"),
        phrase("caught feelings|catch feelings", "fell in love"),
        phrase("kill my vibe|killing my vibe|ruin my vibe", "ruin my mood"),
        phrase("kill my drip", "ruin my style"),
        phrase("pull up on", "come see"),
        phrase("pullin'? up|pulling up", "arriving"),
        phrase("pull up", "arrive"),
        phrase("pulled up", "arrived"),
        phrase("slide through|slidin'? through", "come over"),
        phrase("pop out", "show up"),
        phrase("pop off", "go wild"),
        phrase("flex on '?em|flex on them", "show off in front of them"),
        phrase("fucked me up|fuck me up", "messed me up badly"),
        phrase("fucked up", "messed up"),
        phrase("don't fuck with|dont fuck with|don't fw|dont fw", "don't like"),
        phrase("fuck with", "like"),
        phrase("hit different|hits different", "feels special"),
        phrase("down bad", "desperate"),
        phrase("out of pocket", "out of line"),
        phrase("built different", "unlike anyone else"),
        phrase("locked in", "fully focused"),
        phrase("say less", "say no more"),
        phrase("let him cook|let me cook|let her cook", "let them do their thing"),
        phrase("big mad", "furious"),
        phrase("left on read", "ignored my message"),
        phrase("hit my line|hit up my line", "call me"),
        phrase("throw shade|throwin'? shade", "insult subtly"),
        phrase("spill the tea", "share the gossip"),
        phrase("take the l|took an l|took the l", "take the loss"),
        phrase("got the w|take the w", "got the win"),
        phrase("run it up|runnin'? it up", "make big money"),
        phrase("get the bag|chasing the bag|chasin'? the bag", "make money"),
        phrase("in the cut", "hiding out"),
        phrase("ride or die", "loyal to the end"),
        phrase("real one", "true friend"),
        phrase("day one", "loyal friend from the start"),
        phrase("bad bitch", "gorgeous confident woman"),
        phrase("fine as hell|fine af", "gorgeous"),
        phrase("cold as hell|cold af", "ice cold"),
        phrase("high as hell|high af", "very high"),
        phrase("tired af|tired as hell", "exhausted"),
        phrase("straight fire|is fire|so fire", "amazing"),
        phrase("my whip|new whip|foreign whip", "my car"),
        phrase("iced out", "covered in diamonds"),
        phrase("my ice", "my diamonds"),
        phrase("turn up", "party hard"),
        phrase("turned up|turnt up", "hyped up"),
        phrase("my bad", "my fault"),
        phrase("you feel me|ya feel me", "you know what I mean"),
        phrase("know what i'm sayin'?|you know what i'm sayin'?", "you know what I mean"),
        phrase("acting up|actin'? up", "misbehaving"),
        phrase("talk your shit|talk my shit", "talk trash"),
        phrase("on sight", "immediately"),
        phrase("clout chasin'?|clout chasing", "chasing fame"),
        phrase("no worries", "don't worry"),
        phrase("go off", "go crazy"),
    )

    private val SINGLE_WORD_RULES: List<Rule> = listOf(
        word("finna|boutta|bouta", "about to"),
        word("tryna", "trying to"),
        word("imma|ima", "I am going to"),
        word("ion", "I don't"),
        word("idgaf", "I don't care at all"),
        word("idc", "I don't care"),
        word("idk", "I don't know"),
        word("ngl", "not going to lie"),
        word("tbh", "to be honest"),
        word("smh", "shaking my head"),
        word("wdym", "what do you mean"),
        word("ofc", "of course"),
        word("imo", "in my opinion"),
        word("stfu", "shut up"),
        word("wtf", "what the hell"),
        word("tf", "the hell"),
        word("rn", "right now"),
        word("fr", "for real"),
        word("ong", "I swear"),
        word("af|asf", "so much"),
        word("deadass", "seriously"),
        word("lowkey", "secretly"),
        word("highkey", "openly"),
        word("cappin'|cappin|capping", "lying"),
        word("trippin'|trippin|tripping", "losing your mind"),
        word("buggin'|buggin|bugging", "acting crazy"),
        word("wildin'|wildin|wilding", "going wild"),
        word("flexin'|flexin|flexing", "showing off"),
        word("ghosted", "completely ignored"),
        word("ghosting|ghostin'?", "ignoring"),
        word("bussin'|bussin", "amazing"),
        word("slaps", "sounds amazing"),
        word("banger", "hit song"),
        word("goated", "legendary"),
        word("drip", "style"),
        word("rizz", "charm"),
        word("clout", "fame"),
        word("opps", "enemies"),
        word("shawty|shorty", "girl"),
        word("homie", "friend"),
        word("homies", "friends"),
        word("dawg|bruh", "bro"),
        word("baddie", "gorgeous girl"),
        word("bestie", "best friend"),
        word("salty", "bitter"),
        word("shady|sus", "suspicious"),
        word("crib", "house"),
        word("racks", "stacks of money"),
        word("fasho|fosho", "definitely"),
        word("prolly", "probably"),
        word("hella", "really"),
        word("vibin'|vibin|vibing", "chilling"),
        word("chillin'|chillin", "relaxing"),
        word("wanna", "want to"),
        word("gonna", "going to"),
        word("gotta", "have to"),
        word("kinda", "kind of"),
        word("sorta", "sort of"),
        word("outta", "out of"),
        word("lemme", "let me"),
        word("gimme", "give me"),
        word("dunno", "don't know"),
        word("y'all|ya'll|yall", "you all"),
        word("cuz|'cause", "because"),
        word("tho", "though"),
        word("wit", "with"),
        word("lil", "little"),
        word("mf", "motherfucker"),
        word("mfs", "motherfuckers"),
        word("nothin'", "nothing"),
        word("somethin'", "something"),
        word("doin'", "doing"),
        word("goin'", "going"),
        word("runnin'", "running"),
        word("comin'", "coming"),
        word("talkin'", "talking"),
        word("walkin'", "walking"),
        word("lookin'", "looking"),
        word("waitin'", "waiting"),
        word("thinkin'", "thinking"),
        word("livin'", "living"),
        word("lovin'", "loving"),
        word("hatin'", "hating"),
        word("playin'", "playing"),
        word("stayin'", "staying"),
        word("cryin'", "crying"),
        word("dyin'", "dying"),
        word("lyin'", "lying"),
        word("tryin'", "trying"),
        word("sayin'", "saying"),
        word("tellin'", "telling"),
        word("gettin'", "getting"),
        word("feelin'", "feeling"),
        word("fuckin'", "fucking"),
        word("shootin'", "shooting"),
        word("drivin'", "driving"),
        word("movin'", "moving"),
        word("fallin'", "falling"),
        word("callin'", "calling"),
        word("rollin'", "rolling"),
        word("ballin'", "living rich"),
    )

    private val CONTRACTION_EM = Regex("""(?i)(?<=\s)'em\b|\bem\b(?=\s|$|[.,!?])""")

    fun looksLikeEnglishLyrics(lines: List<String>): Boolean {
        var latinLetters = 0
        var totalLetters = 0
        var markerHits = 0
        for (line in lines) {
            for (ch in line) {
                if (ch.isLetter()) {
                    totalLetters++
                    if (ch in 'A'..'Z' || ch in 'a'..'z') latinLetters++
                }
            }
            markerHits += ENGLISH_MARKERS.findAll(line).count()
        }
        if (totalLetters == 0) return false
        val latinRatio = latinLetters.toDouble() / totalLetters.toDouble()
        return latinRatio >= 0.72 && markerHits >= 2
    }

    fun normalizeLine(line: String): String {
        if (line.isBlank()) return line
        var out = line
            .replace('\u2019', '\'')
            .replace('\u2018', '\'')
        for (rule in MULTI_WORD_RULES) {
            out = rule.regex.replace(out, rule.replacement)
        }
        for (rule in SINGLE_WORD_RULES) {
            out = rule.regex.replace(out, rule.replacement)
        }
        out = CONTRACTION_EM.replace(out, "them")
        return out.replace(Regex("""\s{2,}"""), " ").trim()
    }

    fun normalizeBatch(lines: List<String>, targetLang: String): List<String> {
        val targetBase = targetLang.trim().substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)
        if (targetBase == "en") return lines
        if (!looksLikeEnglishLyrics(lines)) return lines
        return lines.map(::normalizeLine)
    }
}
