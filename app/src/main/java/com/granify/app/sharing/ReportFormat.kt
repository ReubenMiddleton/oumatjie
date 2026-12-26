package com.granify.app.sharing

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Writes the two kinds of report. This is the complete list of what can leave the phone. The same
 * list is in receiver/src/schema.js, and receiver/test/fixtures holds examples that both sides are
 * tested against.
 */
internal class ReportFormat(
    private val install: () -> String,
    private val appVersion: String,
    private val androidLevel: Int,
    private val isStorageLow: () -> Boolean,
) {
    fun daily(state: BookState): JsonObject = buildJsonObject {
        common("daily", requireNotNull(state.day))
        put("low_storage", isStorageLow())
        putJsonObject("health") { HEALTH.forEach { put(it, state.health[it] ?: 0) } }
        if (state.tasks.isNotEmpty()) {
            putJsonObject("tasks") { state.tasks.forEach { (task, counts) -> put(task, taskCounts(counts)) } }
        }
        if (state.googleStatus.isNotEmpty()) put("google_status", numbers(state.googleStatus))
    }

    fun problem(day: String, code: ProblemCode, repeats: Int, note: CrashNote?, status: Int?) = buildJsonObject {
        common("problem", day)
        put("problem", code.wire)
        put("repeats", repeats)
        status?.let { put("status", it) }
        note?.type?.let { put("type", it) }
        note?.at?.takeIf { it.isNotEmpty() }?.let { places -> put("at", JsonArray(places.map(::JsonPrimitive))) }
        note?.screen?.let { put("screen", it) }
        note?.lastTask?.let { put("last_task", it) }
    }

    private fun JsonObjectBuilder.common(kind: String, day: String) {
        put("schema", 1)
        put("kind", kind)
        put("install", install())
        put("day", day)
        put("platform", "android")
        put("app", appVersion)
        put("os", androidLevel)
    }

    private fun taskCounts(counts: TaskCounts) = buildJsonObject {
        counts.plain.forEach { (outcome, times) -> put(outcome, times) }
        counts.byReason.forEach { (outcome, reasons) -> put(outcome, numbers(reasons)) }
    }

    private fun numbers(counts: Map<String, Int>) = buildJsonObject {
        counts.forEach { (name, times) -> put(name, times) }
    }

    private companion object {
        val HEALTH = listOf("starts", "crashes", "freezes", "frozen_frames", "system_kills", "dropped")
    }
}
