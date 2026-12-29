package com.smartprompter.app

import android.content.Context
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DraftFileHelperAndLoggerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        PrompterLogger.clearAllLogs(context)
    }

    @Test
    fun markdownHelper_preservesHeadingsAndBold_cleansOtherSyntax() {
        val prompterNative = "# 章节一\n这是**加粗内容**与正常台词。"
        assertFalse("# and ** must not trigger redundant Markdown strip", DraftFileHelper.hasMarkdownSyntax(prompterNative))

        val richMd = "> 引用开场\n- 列表一 [详情](https://example.com)\n*斜体词* 和 `代码`\n\n# 保留标题\n**保留重点**"
        assertTrue(DraftFileHelper.hasMarkdownSyntax(richMd))
        val converted = DraftFileHelper.parseMarkdownToPrompter(richMd)
        assertTrue(converted.contains("# 保留标题"))
        assertTrue(converted.contains("**保留重点**"))
        assertTrue(converted.contains("详情"))
        assertFalse(converted.contains("https://"))
        assertFalse(converted.contains("> 引用"))
    }

    @Test
    fun textWithUtf8Bom_andDocxRoundTrip_preserveChineseAndXmlChars() {
        val bomFile = File.createTempFile("bom_script", ".txt", context.cacheDir)
        bomFile.writeBytes("\uFEFF# 开场白\n第一行台词。".toByteArray(StandardCharsets.UTF_8))
        val readBom = DraftFileHelper.readTextFromUri(context.contentResolver, Uri.fromFile(bomFile), "bom_script.txt")
        assertFalse("UTF-8 BOM must be stripped", readBom.startsWith("\uFEFF"))
        assertEquals("# 开场白\n第一行台词。", readBom)

        val docxFile = File.createTempFile("roundtrip", ".docx", context.cacheDir)
        val content = "测试段落 & <重点> \"引号\" '单引号'\n第二行内容。"
        DraftFileHelper.writeExportToUri(context.contentResolver, Uri.fromFile(docxFile), "标题A&B", content, "docx")
        val readDocx = DraftFileHelper.readTextFromUri(context.contentResolver, Uri.fromFile(docxFile), "roundtrip.docx")
        assertTrue(readDocx.contains("标题A&B"))
        assertTrue(readDocx.contains("测试段落 & <重点> \"引号\" '单引号'"))
        assertTrue(readDocx.contains("第二行内容。"))
    }

    @Test
    fun logger_isolatesSessions_keepsMax3_andLogsCrashSync() {
        repeat(4) { i ->
            PrompterLogger.startNewSession(context, "1.82.0", 100 + i, 45, 48, 1.15f, false, false, false)
            PrompterLogger.logEvent(context, "SESSION_${i}_EVENT")
            PrompterLogger.endSession(context, "normal_$i")
            PrompterLogger.flush(context)
        }

        // Event outside active session must be ignored
        PrompterLogger.logEvent(context, "STRAY_OUTSIDE_SESSION")
        PrompterLogger.flush(context)

        val combined = PrompterLogger.getRecentLogsCombined(context)
        assertFalse("Oldest 4th session should be trimmed", combined.contains("SESSION_0_EVENT"))
        assertTrue(combined.contains("SESSION_1_EVENT"))
        assertTrue(combined.contains("SESSION_2_EVENT"))
        assertTrue(combined.contains("SESSION_3_EVENT"))
        assertFalse("Events after endSession must not be logged", combined.contains("STRAY_OUTSIDE_SESSION"))

        PrompterLogger.logCrashSync(context, "java.lang.RuntimeException: simulated test crash")
        val withCrash = PrompterLogger.getRecentLogsCombined(context)
        assertTrue(withCrash.contains("simulated test crash"))
    }
}
