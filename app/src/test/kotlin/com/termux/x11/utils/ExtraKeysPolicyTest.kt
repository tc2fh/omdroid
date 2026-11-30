package com.termux.x11.utils

import android.text.TextUtils
import com.termux.shared.termux.extrakeys.ExtraKeyButton
import com.termux.shared.termux.extrakeys.ExtraKeysConstants
import com.termux.shared.termux.extrakeys.ExtraKeysInfo
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExtraKeysPolicyTest {

    @Test
    fun `resolveConfig upgrades null, blank, and legacy default configs to Omarchy default`() {
        assertEquals(ExtraKeysPolicy.OMARCHY_DEFAULT_EXTRA_KEYS, ExtraKeysPolicy.resolveConfig(null))
        assertEquals(ExtraKeysPolicy.OMARCHY_DEFAULT_EXTRA_KEYS, ExtraKeysPolicy.resolveConfig(""))
        assertEquals(ExtraKeysPolicy.OMARCHY_DEFAULT_EXTRA_KEYS, ExtraKeysPolicy.resolveConfig("   \n\t "))
        assertEquals(
            ExtraKeysPolicy.OMARCHY_DEFAULT_EXTRA_KEYS,
            ExtraKeysPolicy.resolveConfig(ExtraKeysPolicy.LEGACY_DEFAULT_EXTRA_KEYS),
        )
        assertEquals(
            ExtraKeysPolicy.OMARCHY_DEFAULT_EXTRA_KEYS,
            ExtraKeysPolicy.resolveConfig("  ${ExtraKeysPolicy.LEGACY_DEFAULT_EXTRA_KEYS}  "),
        )
    }

    @Test
    fun `resolveConfig preserves custom JSON config untouched`() {
        val custom = "[['ESC','TAB','CTRL','ALT','LEFT','DOWN','UP','RIGHT']]"
        assertEquals(custom, ExtraKeysPolicy.resolveConfig(custom))
    }

    @Test
    fun `Omarchy default config parses with SHIFT, SUPER, and SPACE in row 0 and SUPER aliases to META`() {
        assertEquals(
            "META",
            ExtraKeyButton.replaceAlias(ExtraKeysConstants.CONTROL_CHARS_ALIASES, "SUPER"),
        )

        mockkStatic(TextUtils::class)
        try {
            every { TextUtils.join(any(), any<Array<Any>>()) } answers {
                val delimiter = firstArg<CharSequence>()
                val tokens = secondArg<Array<*>>()
                tokens.joinToString(delimiter)
            }

            val info = ExtraKeysInfo(
                ExtraKeysPolicy.OMARCHY_DEFAULT_EXTRA_KEYS,
                "default",
                ExtraKeysConstants.CONTROL_CHARS_ALIASES,
            )
            val matrix = info.matrix
            assertEquals(2, matrix.size)

            val row0 = matrix[0].toList()
            val shiftButton = row0.find { it.key == "SHIFT" }
            assertNotNull(shiftButton, "Row 0 must contain SHIFT")
            assertEquals("/", shiftButton!!.popup?.key)

            val metaButton = row0.find { it.key == "META" }
            assertNotNull(metaButton, "Row 0 must contain META")
            assertEquals("SUPER", metaButton!!.display)
            assertEquals("HOME", metaButton.popup?.key)

            val spaceButton = row0.find { it.key == "SPACE" }
            assertNotNull(spaceButton, "Row 0 must contain SPACE")
            assertEquals("END", spaceButton!!.popup?.key)
        } finally {
            unmockkStatic(TextUtils::class)
        }
    }

    @Test
    fun `shouldAutoUnsetModifiers auto-releases only for regular keys when Termux EK bar behaviour is enabled`() {
        for (regularKey in listOf("SPACE", "UP", "ESC")) {
            assertTrue(
                ExtraKeysPolicy.shouldAutoUnsetModifiers(true, regularKey),
                "expected auto-unset for $regularKey when enabled",
            )
            assertFalse(
                ExtraKeysPolicy.shouldAutoUnsetModifiers(false, regularKey),
                "expected no auto-unset for $regularKey when disabled",
            )
        }

        for (modifierKey in listOf("SHIFT", "META", "SUPER", "CTRL", "ALT", "FN")) {
            assertFalse(
                ExtraKeysPolicy.shouldAutoUnsetModifiers(true, modifierKey),
                "modifier $modifierKey must not auto-unset itself",
            )
            assertFalse(
                ExtraKeysPolicy.shouldAutoUnsetModifiers(false, modifierKey),
                "modifier $modifierKey must not auto-unset when disabled",
            )
        }

        assertFalse(ExtraKeysPolicy.shouldAutoUnsetModifiers(true, null))
        assertFalse(ExtraKeysPolicy.shouldAutoUnsetModifiers(true, ""))
    }
}
