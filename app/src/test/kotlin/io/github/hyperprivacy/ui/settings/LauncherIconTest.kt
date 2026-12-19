package io.github.hyperprivacy.ui.settings

import android.content.pm.PackageManager
import io.github.hyperprivacy.core.conflict.ModuleOverlap
import org.junit.jupiter.api.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LauncherIconTest {
    private val manifest: File = requireNotNull(
        generateSequence(File(System.getProperty("user.dir").orEmpty()).absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/AndroidManifest.xml") }
            .firstOrNull { it.isFile },
    ) { "app/src/main/AndroidManifest.xml not found" }

    @Test
    fun `manifest keeps MAIN MODULE_SETTINGS on MainActivity and MAIN LAUNCHER on alias`() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest)
        val main = elements(doc, "activity").firstOrNull { it.getAttribute("android:name") == MAIN_ACTIVITY }
        assertNotNull(main)
        assertEquals("true", main.getAttribute("android:exported"))
        val mainFilters = intentFilters(main)
        assertTrue(mainFilters.any { ACTION_MAIN in it.actions && ModuleOverlap.SETTINGS_CATEGORY in it.categories })
        assertTrue(mainFilters.none { CATEGORY_LAUNCHER in it.categories })

        val alias = elements(doc, "activity-alias").firstOrNull { it.getAttribute("android:name") == ALIAS_RELATIVE }
        assertNotNull(alias)
        assertEquals(MAIN_ACTIVITY, alias.getAttribute("android:targetActivity"))
        assertEquals("true", alias.getAttribute("android:enabled"))
        assertEquals("true", alias.getAttribute("android:exported"))
        assertEquals(NAMESPACE + ALIAS_RELATIVE, LauncherIcon.ALIAS_CLASS)
        val aliasFilters = intentFilters(alias)
        assertTrue(aliasFilters.any { ACTION_MAIN in it.actions && CATEGORY_LAUNCHER in it.categories })
        assertTrue(aliasFilters.none { ModuleOverlap.SETTINGS_CATEGORY in it.categories })
    }

    @Test
    fun `guard blocks hiding without active framework and settings entry but allows restoring`() {
        assertFalse(LauncherIcon.canHide(frameworkBound = false, hasSettingsEntry = true))
        assertFalse(LauncherIcon.canHide(frameworkBound = true, hasSettingsEntry = false))
        assertTrue(LauncherIcon.canHide(frameworkBound = true, hasSettingsEntry = true))

        val written = mutableListOf<Int>()
        val locked = LauncherIconState(hidden = false, canHide = false)
        assertFalse(locked.enabled)
        assertEquals(locked, LauncherIcon.toggle(locked, hide = true, live = true, written::add) { locked })
        assertTrue(written.isEmpty())

        val active = LauncherIconState(hidden = false, canHide = true)
        val hidden = LauncherIconState(hidden = true, canHide = true)
        assertTrue(active.enabled)
        assertEquals(hidden, LauncherIcon.toggle(active, hide = true, live = true, written::add) { hidden })
        assertEquals(listOf(PackageManager.COMPONENT_ENABLED_STATE_DISABLED), written)

        written.clear()
        val hiddenLocked = LauncherIconState(hidden = true, canHide = false)
        val restored = LauncherIconState(hidden = false, canHide = false)
        assertTrue(hiddenLocked.enabled)
        assertEquals(restored, LauncherIcon.toggle(hiddenLocked, hide = false, live = true, written::add) { restored })
        assertEquals(listOf(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT), written)
    }

    @Test
    fun `demo toggle never touches real component state`() {
        var touched = false
        val start = LauncherIconState(hidden = false, canHide = true)
        val hidden = LauncherIcon.toggle(start, hide = true, live = false, { touched = true }) {
            touched = true
            start
        }
        assertFalse(touched)
        assertEquals(LauncherIconState(hidden = true, canHide = true), hidden)

        val shown = LauncherIcon.toggle(hidden, hide = false, live = false, { touched = true }) {
            touched = true
            hidden
        }
        assertFalse(touched)
        assertEquals(start, shown)
    }

    private data class Filter(val actions: Set<String>, val categories: Set<String>)

    private fun elements(doc: Document, tag: String): List<Element> {
        val nodes = doc.getElementsByTagName(tag)
        return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }
    }

    private fun intentFilters(component: Element): List<Filter> {
        val nodes = component.getElementsByTagName("intent-filter")
        return (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }.map { filter ->
            Filter(names(filter, "action"), names(filter, "category"))
        }
    }

    private fun names(parent: Element, tag: String): Set<String> {
        val nodes = parent.getElementsByTagName(tag)
        return (0 until nodes.length).mapNotNull { (nodes.item(it) as? Element)?.getAttribute("android:name") }.toSet()
    }

    private companion object {
        const val NAMESPACE = "io.github.hyperprivacy"
        const val MAIN_ACTIVITY = ".ui.MainActivity"
        const val ALIAS_RELATIVE = ".ui.LauncherAlias"
        const val ACTION_MAIN = "android.intent.action.MAIN"
        const val CATEGORY_LAUNCHER = "android.intent.category.LAUNCHER"
    }
}
