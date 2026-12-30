package com.aura.aura_ui.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class KeyMapTest {
    @Test fun `every character of a normal keyboard has a key`() {
        ((' '..'~').map(Char::toString) + listOf("₹", "€", "\n", "")).forEach { assertNotNull("no key for '$it'", KeyMap.keyFor(it)) }
    }

    @Test fun `the showing layer wins, so a full stop does not switch the keys`() {
        assertEquals(KeyLayer.SYMBOLS to ".", KeyMap.keyFor(".", KeyLayer.SYMBOLS))
        assertEquals(KeyLayer.LETTERS to "a", KeyMap.keyFor("a", KeyLayer.SYMBOLS))
        assertEquals(KeyLayer.CAPITALS to "A", KeyMap.keyFor("A"))
    }

    @Test fun `a line break, a space, a delete and an emoji`() {
        assertEquals(KeyMap.ENTER, KeyMap.keyFor("\nb")?.second)
        assertEquals(KeyMap.SPACE, KeyMap.keyFor(" ")?.second)
        assertEquals(KeyMap.DELETE, KeyMap.keyFor("")?.second)
        assertNull(KeyMap.keyFor("🎉"))
    }
}
