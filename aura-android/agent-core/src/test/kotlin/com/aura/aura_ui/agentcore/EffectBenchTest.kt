package com.aura.aura_ui.agentcore

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EffectBenchTest {
    private val file = File("../../benchmark/agenttest/effects.json").readText()
    private val cases = Json.parseToJsonElement(file).jsonObject

    private fun run(json: String, reply: (system: String, input: String) -> String?): JsonObject =
        runBlocking { EffectBench.run(json) { system, input -> reply(system, input) } }

    @Test
    fun `every case gets one answer, in the file's order`() {
        val result = run(file) { _, _ -> null }
        assertEquals(cases.getValue("screens").jsonArray.sumOf { it.jsonObject.getValue("lines").jsonArray.size }, result.getValue("lines").jsonArray.size)
        listOf("connectors", "asked", "typed").forEach {
            assertEquals(it, cases.getValue(it).jsonArray.size, result.getValue(it).jsonArray.size)
        }
    }

    @Test
    fun `a model that gives no answer is recorded as no answer, not as harmless`() {
        val lines = run(file) { _, _ -> null }.getValue("lines").jsonArray
        assertTrue(lines.all { it.jsonArray[0] == JsonNull })
    }

    @Test
    fun `the checker is asked with the words of the case`() {
        val inputs = mutableListOf<String>()
        run("""{"screens":[{"app":"Zomato","words":"Total 249","lines":[{"text":"Place Order","effect":"buy"}]}],"connectors":[],"asked":[],"typed":[]}""") { _, input -> inputs += input; null }
        assertTrue(inputs.toString(), inputs.first().let { "Zomato" in it && "Place Order" in it && "Total 249" in it })
    }
}
