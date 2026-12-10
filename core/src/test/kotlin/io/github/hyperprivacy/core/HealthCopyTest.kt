package io.github.hyperprivacy.core

import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Copy gate for the rule-health states. A pending check clears itself once the updated app runs, so
 * no string may suggest the user has to review anything; both languages define the same strings.
 */
class HealthCopyTest {
    private val res: File = requireNotNull(
        generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/res") }
            .firstOrNull { it.isDirectory },
    ) { "app/src/main/res not found" }

    private val zh = names(File(res, "values-zh/strings.xml"))
    private val en = names(File(res, "values/strings.xml"))

    @Test
    fun `the pending state is named and described as automatic`() {
        assertEquals("待验证", zh["health_review"])
        assertEquals("应用已更新，下次运行时自动验证", zh["health_review_desc"])
        assertTrue(en["health_review"].orEmpty().isNotBlank())
        assertTrue(en["health_review_desc"].orEmpty().contains("automatically"))
    }

    @Test
    fun `the idle state is named after the update it depends on`() {
        assertEquals("更新后无拦截", zh["health_idle"])
        assertEquals("%1\$d 项更新后无拦截", zh["attention_idle"])
        assertEquals("应用更新后未再拦截，上报方式可能已变化", zh["health_idle_desc"])
        assertEquals("Silent since update", en["health_idle"])
        assertEquals("%1\$d silent since update", en["attention_idle"])
        assertEquals("No blocks since the app update; reporting may have moved", en["health_idle_desc"])
        assertTrue(CopyWidth.zh(zh.getValue("health_idle")) <= ZH_LABEL_MAX)
        assertTrue(en.getValue("health_idle").length <= EN_LABEL_MAX)
        assertTrue(CopyWidth.zh(zh.getValue("health_idle_desc")) <= ZH_LINE_MAX)
        assertTrue(en.getValue("health_idle_desc").length <= EN_LINE_MAX)
    }

    @Test
    fun `no copy asks the user to review`() {
        val offenders = (zh + en.mapKeys { "en:${it.key}" }).filter { (_, text) ->
            text.contains("复核") || text.contains("to review", ignoreCase = true) ||
                text.contains("needs review", ignoreCase = true) || text.contains("need review", ignoreCase = true)
        }
        assertTrue(offenders.isEmpty(), "Pending is passive: ${offenders.keys}")
    }

    @Test
    fun `the review count string is gone from both languages`() {
        assertFalse("attention_review" in zh)
        assertFalse("attention_review" in en)
    }

    @Test
    fun `health strings exist in both languages and fit a row`() {
        assertEquals(healthKeys(zh), healthKeys(en))
        assertTrue(CopyWidth.zh(zh.getValue("health_review")) <= ZH_LABEL_MAX)
        assertTrue(en.getValue("health_review").length <= EN_LABEL_MAX)
        assertTrue(CopyWidth.zh(zh.getValue("health_review_desc")) <= ZH_LINE_MAX)
        assertTrue(en.getValue("health_review_desc").length <= EN_LINE_MAX)
        assertTrue(CopyWidth.zh(zh.getValue("settings_health_summary")) <= ZH_LINE_MAX)
    }

    private fun healthKeys(map: Map<String, String>): Set<String> =
        map.keys.filter { it.startsWith("health_") || it.startsWith("attention_") }.toSet()

    /** `<string>` and the `other` item of each `<plurals>`, by name. */
    private fun names(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.documentElement.childNodes
        return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }.mapNotNull { node ->
            val text = when (node.tagName) {
                "string" -> node.textContent

                "plurals" -> node.getElementsByTagName("item").let { items ->
                    (0 until items.length).map { items.item(it) as Element }
                        .firstOrNull { it.getAttribute("quantity") == "other" }?.textContent
                }

                else -> null
            }
            text?.let { node.getAttribute("name") to it }
        }.toMap()
    }

    private companion object {
        const val ZH_LABEL_MAX = 6.0
        const val EN_LABEL_MAX = 20
        const val ZH_LINE_MAX = 20.0
        const val EN_LINE_MAX = 56
    }
}
