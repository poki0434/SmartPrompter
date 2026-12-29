package com.smartprompter.app

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Shared offline AI voice-follow alignment engine for MainActivity and FloatingPrompterService.
 *
 * Features:
 * - Pre-indexes raw script into speakable tokens mapped back to exact [rawStart, rawEnd) ranges,
 *   ignoring Markdown headings (#), bold markers (**), punctuation, and whitespace.
 * - Normalizes Arabic numbers, decimals, years, and percentages into spoken Chinese tokens.
 * - Uses high-precision Chinese homophone / near-homophone equivalence buckets while keeping digits strict.
 * - Combines local progression, short-window DP fuzzy alignment, stumble/repeat guard, heading skip,
 *   and bounded on-screen resync to avoid false paragraph jumps.
 */
class SpeechScriptMatcher {

    data class MatchResult(
        val advanced: Boolean,
        val rawOffset: Int,
        val reachedEnd: Boolean,
        val isStumbleRepeat: Boolean
    )

    private data class ScriptToken(
        val ch: Char,
        val group: Int,
        val rawStart: Int,
        val rawEnd: Int,
        val isHeading: Boolean
    )

    private var rawScript: String = ""
    private var tokens: List<ScriptToken> = emptyList()
    private var cursorTokenIdx: Int = 0
    private val unmatchedBuffer = StringBuilder()
    private var pendingHeadingLeadChar: Char = '\u0000'
    private var lastSpeechMs: Long = 0L

    fun setScript(script: String?) {
        rawScript = script ?: ""
        tokens = buildTokens(rawScript)
        cursorTokenIdx = 0
        unmatchedBuffer.setLength(0)
        pendingHeadingLeadChar = '\u0000'
        lastSpeechMs = 0L
    }

    fun resetToRawOffset(rawOffset: Int) {
        val clamped = max(0, min(rawScript.length, rawOffset))
        var idx = tokens.size
        for (i in tokens.indices) {
            val tk = tokens[i]
            if (tk.rawEnd > clamped && tk.rawStart >= clamped) {
                idx = i
                break
            }
            if (tk.rawStart < clamped && tk.rawEnd > clamped) {
                idx = i
                break
            }
        }
        if (clamped == 0) idx = 0
        cursorTokenIdx = idx
        unmatchedBuffer.setLength(0)
        pendingHeadingLeadChar = '\u0000'
        lastSpeechMs = 0L
    }

    fun clearSpokenBuffer() {
        unmatchedBuffer.setLength(0)
        pendingHeadingLeadChar = '\u0000'
        lastSpeechMs = 0L
    }

    fun getCurrentRawOffset(): Int {
        return if (tokens.isEmpty() || cursorTokenIdx >= tokens.size) {
            rawScript.length
        } else {
            tokens[cursorTokenIdx].rawStart
        }
    }

    fun onSpokenDelta(deltaText: String?, visibleRawStart: Int, visibleRawEnd: Int): MatchResult {
        if (tokens.isEmpty() || cursorTokenIdx >= tokens.size) {
            return MatchResult(false, rawScript.length, tokens.isNotEmpty(), false)
        }
        val nowMs = System.currentTimeMillis()
        if (lastSpeechMs > 0L && (nowMs - lastSpeechMs) > 3500L) {
            unmatchedBuffer.setLength(0)
            pendingHeadingLeadChar = '\u0000'
        }
        if (deltaText.isNullOrEmpty()) {
            return MatchResult(false, getCurrentRawOffset(), false, false)
        }

        val normalizedDelta = normalizeSpokenText(deltaText)
        if (normalizedDelta.isEmpty()) {
            return MatchResult(false, getCurrentRawOffset(), false, false)
        }
        lastSpeechMs = nowMs

        val startCursor = cursorTokenIdx
        val usableChars = StringBuilder()
        for (i in 0 until normalizedDelta.length) {
            val ch = normalizedDelta[i]
            if (isPureFiller(ch) && !isCharExpectedSoon(ch, cursorTokenIdx, 4)) {
                continue
            }
            usableChars.append(ch)
        }
        if (usableChars.isEmpty()) {
            return MatchResult(false, getCurrentRawOffset(), false, false)
        }

        // Tier 1: immediate local progression
        var tier1Advanced = false
        var tier1MatchedCount = 0
        var leadingMisses = 0
        var conflictingDigitLock = 0
        for (i in 0 until usableChars.length) {
            if (cursorTokenIdx >= tokens.size) break
            val sp = usableChars[i]
            val spGroup = groupOf(sp)
            val curTok = tokens[cursorTokenIdx]

            val s0 = charMatchScore(sp, spGroup, curTok)
            if (s0 >= 2) {
                cursorTokenIdx++
                tier1Advanced = true
                tier1MatchedCount++
                conflictingDigitLock = 0
                pendingHeadingLeadChar = '\u0000'
                continue
            }

            if (!isOptionalHundredOne(cursorTokenIdx) && isNumericChar(curTok.ch) && isNumericChar(sp)) {
                // Spoken wrong digit conflicts with expected number in script: lock lookahead for this phrase
                conflictingDigitLock = 2
            }

            // Lookahead +1 with exact match (tolerates 1 skipped/dropped non-numeric syllable,
            // plus optional '一' in "百分之百", but NEVER skips a wrong number like 第1步 vs 三步)
            if (conflictingDigitLock <= 0 && cursorTokenIdx + 1 < tokens.size) {
                val canSkipCur = !isNumericChar(curTok.ch) || isOptionalHundredOne(cursorTokenIdx)
                if (canSkipCur) {
                    val s1 = charMatchScore(sp, spGroup, tokens[cursorTokenIdx + 1])
                    if (s1 == 3) {
                        cursorTokenIdx += 2
                        tier1Advanced = true
                        tier1MatchedCount++
                        pendingHeadingLeadChar = '\u0000'
                        continue
                    }
                }
            }
            if (conflictingDigitLock > 0) conflictingDigitLock--

            // Skip optional Markdown heading if speaker jumps right to the body line beneath it
            if (curTok.isHeading) {
                val bodyStart = findFirstNonHeadingAfter(cursorTokenIdx, 24)
                if (bodyStart in (cursorTokenIdx + 1) until tokens.size) {
                    val jumpCursor = matchHeadingBodyStart(bodyStart, usableChars, i)
                    if (jumpCursor > bodyStart) {
                        cursorTokenIdx = jumpCursor
                        tier1Advanced = true
                        tier1MatchedCount += (jumpCursor - bodyStart)
                        pendingHeadingLeadChar = '\u0000'
                        continue
                    }
                    if (!tier1Advanced && i == usableChars.length - 1 &&
                        charMatchScore(sp, spGroup, tokens[bodyStart]) == 3
                    ) {
                        pendingHeadingLeadChar = sp
                    }
                }
            }
            if (!tier1Advanced) {
                leadingMisses++
            }
        }

        // Reject a single coincidental Tier 1 match after >= 3 leading misses in >= 4 char utterances
        // so Tier 2b/Tier 3 can perform multi-character resync instead of sticking on 1 stray character.
        if (tier1Advanced && usableChars.length >= 4 && tier1MatchedCount == 1 && leadingMisses >= 3) {
            cursorTokenIdx = startCursor
            tier1Advanced = false
        }

        if (tier1Advanced) {
            unmatchedBuffer.setLength(0)
            pendingHeadingLeadChar = '\u0000'
            return buildAdvanceResult(startCursor, false)
        }

        appendUnmatchedBuffer(usableChars)

        // Tier 2: short-window fuzzy alignment within [cursor, cursor + 14)
        if (unmatchedBuffer.length >= 3) {
            val tailLen = min(6, unmatchedBuffer.length)
            val tail = unmatchedBuffer.substring(unmatchedBuffer.length - tailLen)
            val windowEnd = min(tokens.size, cursorTokenIdx + 14)
            val localHit = findBestFuzzyWindow(tail, cursorTokenIdx, windowEnd, allowCrossHeading = true)
            if (localHit != null && localHit.matchedChars >= 2 && localHit.exactChars >= 1 && localHit.ratio >= 0.67f) {
                if (localHit.endTokenIdx > cursorTokenIdx && !crossesConflictingNumber(cursorTokenIdx, localHit.startTokenIdx, tail)) {
                    cursorTokenIdx = localHit.endTokenIdx
                    unmatchedBuffer.setLength(0)
                    pendingHeadingLeadChar = '\u0000'
                    return buildAdvanceResult(startCursor, false)
                }
            }

            // Tier 2b: tolerate 1..2 substituted/garbled opening syllables at cursor followed by >=3 sequential matches
            val skipHit = findLeadingSubstitutionAnchor(tail, cursorTokenIdx, windowEnd)
            if (skipHit != null && skipHit.endTokenIdx > cursorTokenIdx) {
                cursorTokenIdx = skipHit.endTokenIdx
                unmatchedBuffer.setLength(0)
                pendingHeadingLeadChar = '\u0000'
                return buildAdvanceResult(startCursor, false)
            }
        }

        // Tier 3: stumble / repeat guard + safe on-screen forward resync
        if (unmatchedBuffer.length >= 3) {
            val repeatLen = min(5, unmatchedBuffer.length)
            val repeatTail = unmatchedBuffer.substring(unmatchedBuffer.length - repeatLen)
            val backStart = max(0, cursorTokenIdx - 10)
            if (backStart < cursorTokenIdx) {
                val backHit = findBestFuzzyWindow(repeatTail, backStart, cursorTokenIdx, allowCrossHeading = false)
                if (backHit != null && backHit.ratio >= 0.70f && backHit.matchedChars >= 2) {
                    return MatchResult(false, getCurrentRawOffset(), false, true)
                }
            }
        }

        if (unmatchedBuffer.length >= 4) {
            val tailLen = min(6, unmatchedBuffer.length)
            val tail = unmatchedBuffer.substring(unmatchedBuffer.length - tailLen)
            val visEndIdx = tokenIndexAfterRaw(max(visibleRawEnd, visibleRawStart))
            val searchStart = min(tokens.size, cursorTokenIdx + 1)
            val searchEnd = min(tokens.size, min(visEndIdx, cursorTokenIdx + 90))
            if (searchStart < searchEnd) {
                val jumpHit = findBestFuzzyWindow(tail, searchStart, searchEnd, allowCrossHeading = true)
                if (jumpHit != null) {
                    val dist = jumpHit.endTokenIdx - cursorTokenIdx
                    val longJumpOk = dist <= 20 || (jumpHit.matchedChars >= 4 && jumpHit.exactChars >= 3)
                    if (longJumpOk && jumpHit.ratio >= 0.75f && jumpHit.exactChars >= 2 && jumpHit.endTokenIdx > cursorTokenIdx) {
                        cursorTokenIdx = jumpHit.endTokenIdx
                        unmatchedBuffer.setLength(0)
                        pendingHeadingLeadChar = '\u0000'
                        return buildAdvanceResult(startCursor, false)
                    }
                }
            }
        }

        return MatchResult(false, getCurrentRawOffset(), cursorTokenIdx >= tokens.size, false)
    }

    private fun buildAdvanceResult(prevCursor: Int, stumble: Boolean): MatchResult {
        val advanced = cursorTokenIdx > prevCursor
        val reachedEnd = cursorTokenIdx >= tokens.size
        return MatchResult(advanced, getCurrentRawOffset(), reachedEnd, stumble)
    }

    private fun matchHeadingBodyStart(
        bodyStart: Int,
        usableChars: CharSequence,
        curPos: Int
    ): Int {
        if (bodyStart + 1 >= tokens.size) return -1
        val curCh = usableChars[curPos]
        val remainingInDelta = usableChars.length - curPos
        // Case A: current delta starts a 2-char match at bodyStart
        if (remainingInDelta >= 2 &&
            charMatchScore(curCh, groupOf(curCh), tokens[bodyStart]) == 3
        ) {
            val nextCh = usableChars[curPos + 1]
            if (charMatchScore(nextCh, groupOf(nextCh), tokens[bodyStart + 1]) >= 2) {
                return bodyStart + 1
            }
        }
        // Case B: single lead char from prior non-advancing chunk + current char match [bodyStart, bodyStart+1]
        if (pendingHeadingLeadChar != '\u0000' &&
            charMatchScore(pendingHeadingLeadChar, groupOf(pendingHeadingLeadChar), tokens[bodyStart]) == 3 &&
            charMatchScore(curCh, groupOf(curCh), tokens[bodyStart + 1]) >= 2
        ) {
            return bodyStart + 2
        }
        return -1
    }

    private fun findFirstNonHeadingAfter(startIdx: Int, maxLookahead: Int): Int {
        val limit = min(tokens.size, startIdx + maxLookahead)
        var idx = startIdx
        while (idx < limit && tokens[idx].isHeading) {
            idx++
        }
        return if (idx < tokens.size && !tokens[idx].isHeading) idx else -1
    }

    private data class FuzzyHit(
        val startTokenIdx: Int,
        val endTokenIdx: Int,
        val ratio: Float,
        val matchedChars: Int,
        val exactChars: Int
    )

    private fun findBestFuzzyWindow(
        query: String,
        rangeStart: Int,
        rangeEnd: Int,
        allowCrossHeading: Boolean
    ): FuzzyHit? {
        val m = query.length
        if (m < 2 || rangeStart >= rangeEnd) return null
        var best: FuzzyHit? = null
        var tieCount = 0

        val qGroups = IntArray(m) { groupOf(query[it]) }

        for (s in rangeStart until rangeEnd) {
            if (!allowCrossHeading && tokens[s].isHeading) continue
            val firstScore = charMatchScore(query[0], qGroups[0], tokens[s])
            // Anchor check: start either on query[0] or query[1] if query[0] was inserted noise
            val secondScore = if (m >= 2) charMatchScore(query[1], qGroups[1], tokens[s]) else 0
            if (firstScore == 0 && secondScore < 3) continue

            // Run compact banded alignment from token s over up to m + 3 tokens
            val maxSpan = min(rangeEnd - s, m + 3)
            var tPos = s
            var qPos = 0
            var matched = 0
            var exact = 0
            var weighted = 0f

            while (qPos < m && tPos < s + maxSpan) {
                val tk = tokens[tPos]
                val sc = charMatchScore(query[qPos], qGroups[qPos], tk)
                if (sc >= 2) {
                    matched++
                    if (sc == 3) {
                        exact++
                        weighted += 1.0f
                    } else {
                        weighted += 0.82f
                    }
                    qPos++
                    tPos++
                } else if (qPos + 1 < m && charMatchScore(query[qPos + 1], qGroups[qPos + 1], tk) == 3) {
                    // 1 insertion/extra syllable in spoken ASR
                    qPos++
                } else if (tPos + 1 < s + maxSpan &&
                    charMatchScore(query[qPos], qGroups[qPos], tokens[tPos + 1]) == 3
                ) {
                    // 1 skipped/omitted char in script
                    tPos++
                } else {
                    // substitution/mismatch
                    qPos++
                    tPos++
                }
            }

            if (matched < 2) continue
            val ratio = weighted / m.toFloat()
            val candidate = FuzzyHit(s, tPos, ratio, matched, exact)
            if (best == null) {
                best = candidate
                tieCount = 1
            } else {
                val diff = candidate.ratio - best.ratio
                if (diff > 0.05f || (diff > -0.02f && candidate.exactChars > best.exactChars)) {
                    best = candidate
                    tieCount = 1
                } else if (kotlin.math.abs(diff) <= 0.02f && candidate.exactChars == best.exactChars) {
                    tieCount++
                }
            }
        }

        if (best != null && tieCount > 2 && best.endTokenIdx - cursorTokenIdx > 15) {
            return null
        }
        return best
    }

    private fun findLeadingSubstitutionAnchor(
        tail: String,
        fromIdx: Int,
        windowEnd: Int
    ): FuzzyHit? {
        if (tail.length < 4 || fromIdx >= windowEnd) return null
        val maxK = min(2, tail.length - 3)
        val searchEnd = min(windowEnd, fromIdx + 12)
        for (k in 1..maxK) {
            val subQuery = tail.substring(k)
            val hit = findBestFuzzyWindow(subQuery, fromIdx, searchEnd, allowCrossHeading = false)
            if (hit != null &&
                hit.startTokenIdx - fromIdx <= 4 &&
                hit.matchedChars >= 3 &&
                hit.exactChars >= 2 &&
                hit.ratio >= 0.80f &&
                !crossesConflictingNumber(fromIdx, hit.startTokenIdx, tail)
            ) {
                return hit
            }
        }
        return null
    }

    private fun crossesConflictingNumber(fromIdx: Int, hitStartIdx: Int, query: String): Boolean {
        val end = min(hitStartIdx, tokens.size)
        for (i in fromIdx until end) {
            if (isNumericChar(tokens[i].ch) && !isOptionalHundredOne(i)) {
                return true
            }
        }
        // Also prevent skipping when cursor is directly on a numeric char and query starts with a different digit
        if (fromIdx < tokens.size && isNumericChar(tokens[fromIdx].ch) && !isOptionalHundredOne(fromIdx)) {
            for (c in query) {
                if (isNumericChar(c) && charMatchScore(c, groupOf(c), tokens[fromIdx]) < 2) {
                    return true
                }
            }
        }
        return false
    }

    private fun isOptionalHundredOne(idx: Int): Boolean {
        return idx > 0 &&
            idx + 1 < tokens.size &&
            tokens[idx].ch == '一' &&
            tokens[idx - 1].ch == '之' &&
            tokens[idx + 1].ch == '百'
    }

    private fun isNumericChar(c: Char): Boolean {
        return when (c) {
            '零', '一', '二', '两', '三', '四', '五', '六', '七', '八', '九', '十', '百', '千', '万' -> true
            else -> false
        }
    }

    private fun tokenIndexAfterRaw(rawEnd: Int): Int {
        for (i in tokens.indices) {
            if (tokens[i].rawStart >= rawEnd) return i
        }
        return tokens.size
    }

    private fun appendUnmatchedBuffer(chars: CharSequence) {
        unmatchedBuffer.append(chars)
        val maxLen = 16
        if (unmatchedBuffer.length > maxLen) {
            unmatchedBuffer.delete(0, unmatchedBuffer.length - maxLen)
        }
    }

    private fun isCharExpectedSoon(ch: Char, fromIdx: Int, lookahead: Int): Boolean {
        val g = groupOf(ch)
        val end = min(tokens.size, fromIdx + lookahead)
        for (i in fromIdx until end) {
            if (charMatchScore(ch, g, tokens[i]) >= 2) return true
        }
        return false
    }

    private fun isPureFiller(ch: Char): Boolean {
        return ch == '嗯' || ch == '啊' || ch == '呃' || ch == '哦' || ch == '唉' || ch == '哎'
    }

    private fun charMatchScore(spoken: Char, spokenGroup: Int, token: ScriptToken): Int {
        if (spoken == token.ch) return 3
        if (spokenGroup > 0 && spokenGroup == token.group) return 2
        return 0
    }

    private fun buildTokens(script: String): List<ScriptToken> {
        if (script.isEmpty()) return emptyList()
        val out = ArrayList<ScriptToken>(script.length)
        val len = script.length
        var lineStart = 0
        while (lineStart < len) {
            val nl = script.indexOf('\n', lineStart)
            val lineEnd = if (nl == -1) len else nl

            var pos = lineStart
            var isHeading = false
            var hashCount = 0
            while (pos + hashCount < lineEnd && script[pos + hashCount] == '#') {
                hashCount++
            }
            if (hashCount in 1..6 && pos + hashCount < lineEnd && script[pos + hashCount] == ' ') {
                isHeading = true
                pos += hashCount + 1
            }

            while (pos < lineEnd) {
                val c = script[pos]
                if (c in '0'..'9') {
                    val numStart = pos
                    while (pos < lineEnd && script[pos] in '0'..'9') {
                        pos++
                    }
                    val intStr = script.substring(numStart, pos)
                    var fracStr = ""
                    if (pos + 1 < lineEnd && script[pos] == '.' && script[pos + 1] in '0'..'9') {
                        pos++ // skip dot
                        val fracStart = pos
                        while (pos < lineEnd && script[pos] in '0'..'9') {
                            pos++
                        }
                        fracStr = script.substring(fracStart, pos)
                    }
                    var hasPercent = false
                    if (pos < lineEnd && (script[pos] == '%' || script[pos] == '％')) {
                        hasPercent = true
                        pos++
                    }
                    val followedByYear = (pos < lineEnd && script[pos] == '年')
                    val expanded = expandNumberToChinese(intStr, fracStr, hasPercent, followedByYear)
                    for (k in 0 until expanded.length) {
                        val ec = expanded[k]
                        out.add(ScriptToken(ec, groupOf(ec), numStart, pos, isHeading))
                    }
                    continue
                }

                val lc = Character.toLowerCase(c)
                if (Character.isLetter(lc)) {
                    out.add(ScriptToken(lc, groupOf(lc), pos, pos + 1, isHeading))
                }
                pos++
            }

            lineStart = if (nl == -1) len else nl + 1
        }
        return out
    }

    private fun normalizeSpokenText(raw: String): String {
        val sb = StringBuilder(raw.length)
        val len = raw.length
        var i = 0
        while (i < len) {
            val c = raw[i]
            if (c in '0'..'9') {
                val start = i
                while (i < len && raw[i] in '0'..'9') i++
                val intStr = raw.substring(start, i)
                var fracStr = ""
                if (i + 1 < len && raw[i] == '.' && raw[i + 1] in '0'..'9') {
                    i++
                    val fStart = i
                    while (i < len && raw[i] in '0'..'9') i++
                    fracStr = raw.substring(fStart, i)
                }
                var hasPct = false
                if (i < len && (raw[i] == '%' || raw[i] == '％')) {
                    hasPct = true
                    i++
                }
                val followedByYear = (i < len && raw[i] == '年')
                sb.append(expandNumberToChinese(intStr, fracStr, hasPct, followedByYear))
                continue
            }
            val lc = Character.toLowerCase(c)
            if (Character.isLetter(lc)) {
                sb.append(lc)
            }
            i++
        }
        return sb.toString()
    }

    private fun expandNumberToChinese(
        intStr: String,
        fracStr: String,
        hasPercent: Boolean,
        followedByYear: Boolean
    ): String {
        val sb = StringBuilder()
        if (hasPercent) {
            sb.append("百分之")
        }

        val asYear = fracStr.isEmpty() && !hasPercent && followedByYear &&
            intStr.length == 4 && (intStr.startsWith("19") || intStr.startsWith("20"))
        val digitByDigit = asYear ||
            (intStr.length > 4) ||
            (intStr.length > 1 && intStr.startsWith("0"))

        if (digitByDigit) {
            for (ch in intStr) {
                sb.append(digitCharToZh(ch))
            }
        } else {
            val value = intStr.toIntOrNull() ?: 0
            sb.append(intToChinese(value))
        }

        if (fracStr.isNotEmpty()) {
            sb.append('点')
            for (ch in fracStr) {
                sb.append(digitCharToZh(ch))
            }
        }
        return sb.toString()
    }

    private fun digitCharToZh(c: Char): Char {
        return when (c) {
            '0' -> '零'
            '1' -> '一'
            '2' -> '二'
            '3' -> '三'
            '4' -> '四'
            '5' -> '五'
            '6' -> '六'
            '7' -> '七'
            '8' -> '八'
            '9' -> '九'
            else -> c
        }
    }

    private fun intToChinese(n: Int): String {
        if (n <= 0) return "零"
        if (n >= 10000) return n.toString().map { digitCharToZh(it) }.joinToString("")
        val digits = charArrayOf('零', '一', '二', '三', '四', '五', '六', '七', '八', '九')
        val sb = StringBuilder()
        val thousands = n / 1000
        val hundreds = (n % 1000) / 100
        val tens = (n % 100) / 10
        val ones = n % 10

        var needZero = false
        if (thousands > 0) {
            sb.append(digits[thousands]).append('千')
        }
        if (hundreds > 0) {
            sb.append(digits[hundreds]).append('百')
        } else if (thousands > 0 && (tens > 0 || ones > 0)) {
            needZero = true
        }
        if (tens > 0) {
            if (needZero) {
                sb.append('零')
                needZero = false
            }
            if (tens == 1 && thousands == 0 && hundreds == 0) {
                sb.append('十')
            } else {
                sb.append(digits[tens]).append('十')
            }
        } else if ((thousands > 0 || hundreds > 0) && ones > 0) {
            needZero = true
        }
        if (ones > 0) {
            if (needZero) sb.append('零')
            sb.append(digits[ones])
        }
        return sb.toString()
    }

    companion object {
        private val HOMOPHONE_GROUPS = HashMap<Char, Int>(1024)

        init {
            val buckets = arrayOf(
                "的地得",
                "在再载",
                "他她它",
                "二两",
                "是事式市世试视适室",
                "做作坐座",
                "以已医仪意易艺益议",
                "有又友右由",
                "和合何河核",
                "为位未味维微围卫",
                "到道导倒",
                "就旧久救究",
                "会回汇惠绘",
                "要药腰摇",
                "可科刻克课客",
                "进近尽禁紧金今筋",
                "出初除处触",
                "发法罚",
                "用拥永泳",
                "过果国",
                "后候厚",
                "前钱浅潜千签",
                "间见建健件减简检",
                "面免棉",
                "变便遍边编辨",
                "点电店典",
                "线现限先鲜显险纤",
                "分份粉纷",
                "关观官管惯",
                "机肌基积极级及急即集记技剂季既际寄继计",
                "器气起期其奇齐企弃启",
                "效小笑消销校",
                "复肤腹副付负服符浮幅福富附",
                "术数树束舒输书熟属塑素速诉",
                "脂只知直值止指制质治置致至志支",
                "吸西息细系洗喜希稀习",
                "美每没眉",
                "针真诊阵振珍",
                "正症证政整",
                "痛通同统",
                "肿中重种终",
                "疤八把吧巴拔",
                "痕很狠恨",
                "血学雪穴",
                "液也夜业页叶",
                "膜磨模摩末",
                "皮批疲",
                "层曾",
                "成程城承撑称",
                "斑班般版板半办伴",
                "皱周轴洲骤",
                "纹文闻稳问温",
                "眼演严颜研验延",
                "鼻比必闭避笔壁毕",
                "恢灰挥",
                "提体题替",
                "填天甜添田",
                "溶容融荣",
                "雕掉调",
                "廓扩括阔",
                "态太台抬",
                "度都独读肚堵",
                "案按暗安",
                "例力立利理里离丽历",
                "解姐接结节界介借",
                "决觉绝",
                "护户互呼",
                "疗聊料",
                "需须虚许续序",
                "注主住助柱著",
                "项想向像象相香",
                "误无五物务雾午舞武",
                "选宣悬旋",
                "择则责泽",
                "推腿退",
                "价加家假架驾佳",
                "格个各哥歌割隔",
                "贵归规轨",
                "买买卖迈脉",
                "花化画话划滑华",
                "时实十师石食识史使始",
                "月越约跃阅",
                "量亮凉良粮",
                "零灵龄领令另",
                "三山散删闪善",
                "四似死司思丝私",
                "六流留刘柳溜",
                "九久酒",
                "百白摆拜败",
                "万完晚玩弯",
                "那哪拿",
                "这着折",
                "从重虫崇",
                "对队堆",
                "动懂冻洞",
                "被倍备背北",
                "讲奖降将",
                "让壤",
                "去区曲取趣",
                "看刊",
                "说硕",
                "生声升省胜剩盛",
                "身深伸神审甚"
            )
            // Note: keep group IDs deterministic; avoid mapping same char twice cleanly (first wins)
            for (i in buckets.indices) {
                val gid = i + 1
                val groupChars = buckets[i]
                for (c in groupChars) {
                    if (!HOMOPHONE_GROUPS.containsKey(c)) {
                        HOMOPHONE_GROUPS[c] = gid
                    }
                }
            }
        }

        private fun groupOf(c: Char): Int {
            return HOMOPHONE_GROUPS[c] ?: 0
        }
    }
}
