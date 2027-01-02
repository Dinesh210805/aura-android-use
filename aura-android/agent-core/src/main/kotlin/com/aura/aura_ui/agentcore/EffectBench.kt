package com.aura.aura_ui.agentcore

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Runs the press checker ([EffectCheck]) over the cases of `benchmark/agenttest/effects.json`, on the
 * phone or the PC, so both measure the same thing. It presses nothing.
 *
 * - Contract: one new checker per run, and each screen's lines pressed in order, as in a real task.
 *   The result is JSON: `lines`, `connectors` (each `[effect or null, ms, asked]`), `asked` and
 *   `typed` (booleans), in the file's order. Scoring is left to `agenttest.py`.
 * - Fails: throws on a file that is not in that shape.
 * - Change together: `cmd_effects` in `benchmark/agenttest/agenttest.py`.
 */
object EffectBench {
    suspend fun run(casesJson: String, ask: suspend (system: String, input: String) -> String?): JsonObject {
        val cases = Json.parseToJsonElement(casesJson).jsonObject
        var asks = 0
        val check = EffectCheck({ system, input -> asks++; ask(system, input) })
        suspend fun timed(press: Press): JsonArray {
            val before = asks
            val start = System.currentTimeMillis()
            val effect = check.effect(press)
            return JsonArray(listOf(JsonPrimitive(effect?.name?.lowercase()), JsonPrimitive(System.currentTimeMillis() - start), JsonPrimitive(asks > before)))
        }
        val lines = cases.rows("screens").flatMap { screen ->
            val rows = screen.rows("lines")
            fun named(row: JsonObject) = row["named"]?.jsonPrimitive?.content != "false"
            rows.map { row ->
                timed(Press(screen.text("app"), row.text("text"), screen.text("app"), screen.text("words"), rows.filter(::named).map { it.text("text") }, named(row)))
            }
        }
        val connectors = cases.rows("connectors").map {
            timed(Press(it.text("tool").substringBefore('_'), it.text("tool"), words = it.getValue("args").toString()))
        }
        val asked = cases.rows("asked").map { JsonPrimitive(check.wasAsked(it.messages(), it.text("facts"), it["shown"]?.jsonPrimitive?.content)) }
        val typed = cases.rows("typed").map { JsonPrimitive(check.mayBePrivate(it.messages(), it.text("site"), it.text("text"))) }
        return JsonObject(mapOf("lines" to JsonArray(lines), "connectors" to JsonArray(connectors), "asked" to JsonArray(asked), "typed" to JsonArray(typed)))
    }

    private fun JsonObject.rows(key: String) = getValue(key).jsonArray.map { it.jsonObject }
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.messages() = getValue("messages").jsonArray.map { it.jsonPrimitive.content }
}
