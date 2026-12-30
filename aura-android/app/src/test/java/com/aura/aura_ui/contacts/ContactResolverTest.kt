package com.aura.aura_ui.contacts

import com.aura.aura_ui.data.database.dao.AuraContactDao
import com.aura.aura_ui.data.database.entities.AuraContactEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Robolectric for the resolver's use of `org.json`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ContactResolverTest {
    private val noDao = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AuraContactDao::class.java)) { _, _, _ -> error("not read here") } as AuraContactDao
    private val resolver = ContactResolver(noDao)

    private fun find(said: String, vararg names: String) = resolver.resolveFromList(
        said, names.mapIndexed { i, name -> AuraContactEntity("$i", name, phoneNumbers = """["+1415555010$i"]""") },
    )

    @Test
    fun `an exact name wins over one that only sounds a little like it`() {
        val found = find("Testina", "Hugo Pereira", "Testina")
        assertEquals("Testina", (found as ResolveResult.AutoResolve).match.displayName)
    }

    @Test
    fun `two people with that name are still asked about`() {
        assertTrue(find("Ravi", "Ravi", "Ravi Kumar") is ResolveResult.Disambiguate)
    }
}
