package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory

class SettingsActivityManifestTest {
    @Test
    fun `settings activity is declared internally with expected launch and recents attributes`() {
        val config = Properties()
        checkNotNull(javaClass.getResourceAsStream("/com/android/tools/test_config.properties"))
            .use { config.load(it) }
        val manifest = File(checkNotNull(config.getProperty("android_merged_manifest")))
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val activities = factory.newDocumentBuilder().parse(manifest).getElementsByTagName("activity")
        val android = "http://schemas.android.com/apk/res/android"
        val target =
            (0 until activities.length)
                .map { activities.item(it) as Element }
                .single { it.getAttributeNS(android, "name") == "com.phoshdroid.app.SettingsActivity" }

        assertNotEquals("false", target.getAttributeNS(android, "enabled"))
        assertEquals("false", target.getAttributeNS(android, "exported"))
        assertEquals(0, target.getElementsByTagName("intent-filter").length)
        assertEquals("true", target.getAttributeNS(android, "excludeFromRecents"))
        assertEquals("com.phoshdroid.app.settings", target.getAttributeNS(android, "taskAffinity"))
        assertEquals("singleTop", target.getAttributeNS(android, "launchMode"))
        assertEquals(
            setOf(
                "orientation",
                "screenSize",
                "screenLayout",
                "smallestScreenSize",
                "keyboard",
                "keyboardHidden",
            ),
            target.getAttributeNS(android, "configChanges").split("|").filter { it.isNotEmpty() }.toSet(),
        )
        assertFalse(target.hasAttributeNS(android, "parentActivityName"))
    }
}
