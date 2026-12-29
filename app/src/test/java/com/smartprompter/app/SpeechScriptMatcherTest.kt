package com.smartprompter.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SpeechScriptMatcherTest {

    @Test
    fun exactProgression_acrossHeadingsAndBoldMarkers_hasZeroDrift() {
        val script = "# 第一章\n## 小节标题\n\n大家好，欢迎**重点关注**今天的《分享》！"
        val matcher = SpeechScriptMatcher()
        matcher.setScript(script)

        // Read heading itself
        val r0 = matcher.onSpokenDelta("第一章小节标题", 0, script.length)
        assertTrue(r0.advanced)
        assertEquals(script.indexOf('大'), r0.rawOffset)

        // Read normal + bold + punctuation
        val r1 = matcher.onSpokenDelta("大家好欢迎重点关注", 0, script.length)
        assertTrue(r1.advanced)
        assertEquals(script.indexOf('今'), r1.rawOffset)

        val r2 = matcher.onSpokenDelta("今天的分享", 0, script.length)
        assertTrue(r2.advanced)
        assertTrue(r2.reachedEnd)
        assertEquals(script.length, r2.rawOffset)
    }

    @Test
    fun homophones_andMedicalConfusables_matchSmoothly() {
        val script = "他在认真做着两个腹部的吸脂修复手术，真皮层没有疤痕"
        val matcher = SpeechScriptMatcher()
        matcher.setScript(script)

        // Common Zipformer homophone substitutions:
        // 在->再, 做->作, 两->二, 腹->复, 脂->只, 复->肤, 真->针, 疤->把
        val spoken = "他再认真作着二个复部的吸只修肤手术针皮层没有把痕"
        val res = matcher.onSpokenDelta(spoken, 0, script.length)
        assertTrue(res.advanced)
        assertTrue(res.reachedEnd)
    }

    @Test
    fun numbers_decimals_years_percents_expandAndMatch() {
        val script = "需要15分钟，成功率100%，休息105天或0.5小时，在2026年共2000人分2批"
        val matcher = SpeechScriptMatcher()
        matcher.setScript(script)

        val r1 = matcher.onSpokenDelta("需要十五分钟成功率百分之百", 0, script.length)
        assertTrue(r1.advanced)
        assertEquals(script.indexOf('休'), r1.rawOffset)

        val r2 = matcher.onSpokenDelta("休息一百零五天或零点五小时", 0, script.length)
        assertTrue(r2.advanced)
        assertEquals(script.indexOf('在'), r2.rawOffset)

        val r3 = matcher.onSpokenDelta("在二零二六年共两千人分两批", 0, script.length)
        assertTrue(r3.advanced)
        assertTrue(r3.reachedEnd)
    }

    @Test
    fun numbers_alsoMatchWhenAsrOutputsDigitsDirectly() {
        val script = "第15天恢复50%效果"
        val matcher = SpeechScriptMatcher()
        matcher.setScript(script)

        val res = matcher.onSpokenDelta("第15天恢复50%效果", 0, script.length)
        assertTrue(res.advanced)
        assertTrue(res.reachedEnd)
    }

    @Test
    fun wrongNumber_isStrictlyRejected() {
        val script = "第1步很重要，第2步更关键"
        val matcher = SpeechScriptMatcher()
        matcher.setScript(script)

        matcher.onSpokenDelta("第", 0, script.length)
        val before = matcher.getCurrentRawOffset()
        assertEquals(script.indexOf('1'), before)

        val wrong2 = matcher.onSpokenDelta("二", 0, script.length)
        assertFalse(wrong2.advanced)
        assertEquals(before, matcher.getCurrentRawOffset())

        val wrong3 = matcher.onSpokenDelta("三步", 0, script.length)
        assertFalse(wrong3.advanced)
        assertEquals(before, matcher.getCurrentRawOffset())

        val right1 = matcher.onSpokenDelta("一", 0, script.length)
        assertTrue(right1.advanced)
        assertEquals(script.indexOf('步'), right1.rawOffset)
    }

    @Test
    fun fillers_ignoredWhenNotInScript_butMatchedWhenInScript() {
        val scriptNoFillers = "今天开始录制"
        val m1 = SpeechScriptMatcher()
        m1.setScript(scriptNoFillers)
        val r1 = m1.onSpokenDelta("嗯今天啊开始呃哦录制", 0, scriptNoFillers.length)
        assertTrue(r1.advanced)
        assertTrue(r1.reachedEnd)

        val scriptWithFiller = "嗯好的我明白了"
        val m2 = SpeechScriptMatcher()
        m2.setScript(scriptWithFiller)
        val r2 = m2.onSpokenDelta("嗯", 0, scriptWithFiller.length)
        assertTrue(r2.advanced)
        assertEquals(scriptWithFiller.indexOf('好'), r2.rawOffset)
    }

    @Test
    fun headingSkip_worksBothSingleChunkAndSplitStreamingChunks() {
        val script = "# 开场简介\n大家好，欢迎观看。"

        val mSingle = SpeechScriptMatcher()
        mSingle.setScript(script)
        val rSingle = mSingle.onSpokenDelta("大家好", 0, script.length)
        assertTrue(rSingle.advanced)
        assertEquals(script.indexOf('欢'), rSingle.rawOffset)

        val mSplit = SpeechScriptMatcher()
        mSplit.setScript(script)
        val a = mSplit.onSpokenDelta("大", 0, script.length)
        assertFalse("1 char should wait before skipping heading", a.advanced)
        val b = mSplit.onSpokenDelta("家好", 0, script.length)
        assertTrue(b.advanced)
        assertEquals(script.indexOf('欢'), b.rawOffset)
    }

    @Test
    fun tier2FuzzyWindow_recoversFromAsrInsertionOrSubstitutionNoise() {
        val script = "今天我们要聊的是临床安全管理"
        val matcher = SpeechScriptMatcher()
        matcher.setScript(script)

        // Two consecutive misrecognized chars "我门" -> "窝闷", followed by "要聊的"
        val r1 = matcher.onSpokenDelta("今天", 0, script.length)
        assertEquals(script.indexOf('我'), r1.rawOffset)

        val r2 = matcher.onSpokenDelta("窝闷", 0, script.length)
        assertFalse(r2.advanced)

        val r3 = matcher.onSpokenDelta("要聊的", 0, script.length)
        assertTrue("Tier 2 fuzzy window should recover across 窝闷要聊的", r3.advanced)
        assertEquals(script.indexOf('是'), r3.rawOffset)
    }

    @Test
    fun stumbleRepeatGuard_holdsCursorWithoutJumping_thenResumesCleanly() {
        val script = "我们在术前设计的时候一定要注意切口张力和对称性平衡"
        val matcher = SpeechScriptMatcher()
        matcher.setScript(script)

        val r1 = matcher.onSpokenDelta("我们在术前设计的时候", 0, script.length)
        val cursorAtYi = script.indexOf('一')
        assertEquals(cursorAtYi, r1.rawOffset)

        // Speaker stumbles and repeats "设计的时候"
        val repeat = matcher.onSpokenDelta("计的时候", 0, script.length)
        assertFalse(repeat.advanced)
        assertTrue(repeat.isStumbleRepeat)
        assertEquals(cursorAtYi, matcher.getCurrentRawOffset())

        // Speaker continues forward cleanly
        val resume = matcher.onSpokenDelta("一定要注意切口张力", 0, script.length)
        assertTrue(resume.advanced)
        assertEquals(script.indexOf('和'), resume.rawOffset)
    }

    @Test
    fun tier3BoundedResync_blocksShortCommonWordsAndOffscreenJumps_allowsDistinctVisibleJump() {
        val script = "第一段讲术前沟通细节其实非常重要，很多朋友可能会忽略我们。" +
            "第二段讲解手术切口缝合与精细拆线护理步骤，最后还有术后防晒说明。"
        val matcher = SpeechScriptMatcher()
        matcher.setScript(script)

        matcher.onSpokenDelta("第一段讲术前沟通", 0, script.length)
        val posBefore = matcher.getCurrentRawOffset()

        // Short common phrase "我们" later in first paragraph must not jump far ahead
        val shortCommon = matcher.onSpokenDelta("我们", 0, script.length)
        assertFalse(shortCommon.advanced)
        assertEquals(posBefore, matcher.getCurrentRawOffset())
        matcher.clearSpokenBuffer()

        // If target phrase is outside visibleRawEnd, Tier 3 must NOT jump off-screen
        val restrictedVisibleEnd = script.indexOf("第二段")
        val offscreenAttempt = matcher.onSpokenDelta("拆线护理步骤", 0, restrictedVisibleEnd)
        assertFalse(offscreenAttempt.advanced)
        assertEquals(posBefore, matcher.getCurrentRawOffset())
        matcher.clearSpokenBuffer()

        // When visible on screen, >=4 distinct phrase resyncs cleanly
        val onScreenResync = matcher.onSpokenDelta("手术切口缝合与精细拆线", 0, script.length)
        assertTrue(onScreenResync.advanced)
        assertEquals(script.indexOf('护'), onScreenResync.rawOffset)
    }

    @Test
    fun resetToRawOffset_resetsBackwardsAfterHalfScreenScrollbackAndClearsStaleBuffer() {
        val script = "第一句内容是关于术前准备。第二句内容是关于麻醉安全。第三句内容是关于术后护理。"
        val matcher = SpeechScriptMatcher()
        matcher.setScript(script)

        matcher.onSpokenDelta("第一句内容是关于术前准备第二句内容", 0, script.length)
        assertTrue(matcher.getCurrentRawOffset() >= script.indexOf('是', script.indexOf("第二句")))

        // Half-screen scrollback brings user back to start of second sentence
        val sentence2Start = script.indexOf("第二句")
        matcher.resetToRawOffset(sentence2Start)
        assertEquals(sentence2Start, matcher.getCurrentRawOffset())

        val r = matcher.onSpokenDelta("第二句内容是关于麻醉安全", 0, script.length)
        assertTrue(r.advanced)
        assertEquals(script.indexOf("第三句"), r.rawOffset)
    }

    @Test
    fun mixedEnglishNumbersAndEdgeCases_doNotCrash() {
        val matcher = SpeechScriptMatcher()
        matcher.setScript("")
        assertFalse(matcher.onSpokenDelta("测试", 0, 0).advanced)

        matcher.setScript("...，，，！！")
        assertFalse(matcher.onSpokenDelta("测试", 0, 5).advanced)

        val mixed = "本次使用Botox共100ml开启AI跟读"
        matcher.setScript(mixed)
        assertFalse(matcher.onSpokenDelta(null, 0, mixed.length).advanced)
        val res = matcher.onSpokenDelta("本次使用botox共一百ml开启ai跟读", 0, mixed.length)
        assertTrue(res.advanced)
        assertTrue(res.reachedEnd)
    }

    @Test
    fun longScriptStressSimulation_withNoisyStreamingChunks_progressesMonotonically() {
        val unit = "大家好我是主刀医生，今天分享第3次微创修复的15项核心注意事项。" +
            "请先确认皮肤状态是否稳定，然后再逐步评估肿胀期与**恢复周期**。\n"
        val sb = StringBuilder("# 长文稿压测标题\n")
        repeat(28) { idx ->
            if (idx % 5 == 0) sb.append("## 第").append(idx + 1).append("部分\n")
            sb.append(unit)
        }
        val script = sb.toString()
        assertTrue(script.length > 1500)

        val matcher = SpeechScriptMatcher()
        matcher.setScript(script)

        // Build clean read sequence matching natural speech (skipping markdown headings + substituting noise)
        val rng = Random(42)
        val homophoneSwap = mapOf('的' to '地', '在' to '再', '是' to '事', '复' to '肤', '脂' to '只')
        val spokenFeed = StringBuilder()
        var i = 0
        while (i < script.length) {
            val nl = script.indexOf('\n', i).let { if (it == -1) script.length else it }
            val line = script.substring(i, nl)
            if (line.startsWith("#")) {
                i = nl + 1
                continue
            }
            val cleanLine = line
                .replace("**", "")
                .replace("15", "十五")
                .replace("3", "三")
            for (ch in cleanLine) {
                if (!Character.isLetterOrDigit(ch)) continue
                val roll = rng.nextInt(100)
                when {
                    roll < 6 -> Unit // 6% dropped syllable
                    roll < 12 -> spokenFeed.append(homophoneSwap[ch] ?: ch) // homophone
                    roll < 15 -> spokenFeed.append(ch).append('嗯') // filler insertion
                    else -> spokenFeed.append(ch)
                }
            }
            i = nl + 1
        }

        var prevOffset = 0
        var idx = 0
        var advances = 0
        while (idx < spokenFeed.length) {
            val step = rng.nextInt(1, 6)
            val end = minOf(spokenFeed.length, idx + step)
            val chunk = spokenFeed.substring(idx, end)
            val res = matcher.onSpokenDelta(chunk, prevOffset, minOf(script.length, prevOffset + 220))
            assertTrue("Offset must never move backward ($prevOffset -> ${res.rawOffset})", res.rawOffset >= prevOffset)
            if (res.advanced) {
                advances++
                prevOffset = res.rawOffset
            }
            idx = end
        }
        assertTrue("Expected continuous monotonic progression across 1500+ chars, reached $prevOffset / ${script.length}",
            prevOffset > script.length * 0.90 && advances > 150)
    }

    @Test
    fun realZipformerZh14mOutputs_align100PercentAcrossHeadingBoldHomophoneAndDroppedDigit() {
        val script = "# 国际金融演讲\n" +
            "对我做了**介绍**。那么我想说的是，大家如果对我的研究感兴趣，\n" +
            "重点想谈3个问题：首先就是这一轮全球**金融动荡**的表现，" +
            "深入地分析这一次全球金融动荡背后的根源。"

        val stream0 = listOf("对", "我", "做", "了", "介", "绍", "那", "么", "我", "想", "说", "的", "是", "大", "家", "如", "果", "对", "我", "的", "研", "究", "感", "兴", "趣")
        val stream1 = listOf("重", "点", "想", "谈", "个", "问", "题", "首", "先", "就", "是", "这", "一", "轮", "全", "球", "进", "入", "动", "荡", "的", "表", "现")
        val stream8k = listOf("深", "入", "的", "分", "析", "这", "一", "次", "全", "球", "金", "融", "动", "荡", "背", "后", "的", "根", "源")

        val matcher = SpeechScriptMatcher()
        matcher.setScript(script)
        var prev = 0
        for (tok in stream0 + stream1 + stream8k) {
            val res = matcher.onSpokenDelta(tok, prev, script.length)
            assertTrue("Offset must never move backward ($prev -> ${res.rawOffset})", res.rawOffset >= prev)
            prev = res.rawOffset
        }
        assertEquals("Real Zipformer-zh-14M stream should reach exact end of script", script.length, prev)
    }
}
