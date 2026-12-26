package com.granify.app.sharing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A report as sentences she can read. Leaves nothing important out: the exact list is on "More about this". */
internal fun inPlainWords(report: String): List<String>? = runCatching {
    val json = Json.parseToJsonElement(report).jsonObject
    val day = LocalDate.parse(json.text("day")).format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH))
    val details = if (json.text("kind") == "daily") dailyWords(json) else listOf(problemWords(json.text("problem")))
    listOf("About $day") + details + "Oumatjie version ${json.text("app")}, Android level ${json.text("os")}."
}.getOrNull()

private fun dailyWords(json: JsonObject): List<String> {
    val health = json.getValue("health").jsonObject
    val tasks = json["tasks"]?.jsonObject.orEmpty()
    val slow = health.number("frozen_frames")
    val stops = health.number("crashes") + health.number("freezes") + health.number("system_kills")
    return listOfNotNull(
        "Oumatjie was opened ${times(health.number("starts"))}.",
        "It stopped working ${times(stops)}.".takeIf { stops > 0 },
        "It was slow to respond ${times(slow)}.".takeIf { slow > 0 },
        "The phone is almost full.".takeIf { json.text("low_storage") == "true" },
    ) + tasks.map { (task, counts) -> taskWords(task, counts.jsonObject) }
}

private fun taskWords(task: String, counts: JsonObject): String {
    val worked = counts["ok"]?.jsonPrimitive?.int ?: 0
    val other = counts.values.sumOf { value ->
        if (value is JsonPrimitive) value.int else value.jsonObject.values.sumOf { it.jsonPrimitive.int }
    } - worked
    val name = when (task) {
        TaskCode.SIGN_IN.wire -> "Signing in"
        TaskCode.RESTORE.wire -> "Checking your account"
        TaskCode.RECONNECT.wire -> "Connecting again"
        TaskCode.LOAD_INBOX.wire -> "Getting your mail"
        TaskCode.OPEN_MESSAGE.wire -> "Opening a message"
        else -> "Opening a document"
    }
    val unfinished = if (other == 0) "" else ", not finished ${times(other)}"
    return "$name: worked ${times(worked)}$unfinished."
}

private fun problemWords(problem: String) = when (problem) {
    ProblemCode.CRASH.wire -> "Oumatjie stopped working."
    ProblemCode.FREEZE.wire -> "Oumatjie stopped responding."
    ProblemCode.START_FAILED.wire -> "Oumatjie could not start."
    ProblemCode.SIGNED_OUT.wire -> "Google asked you to sign in again."
    ProblemCode.SIGN_IN_FAILING.wire -> "Signing in with Google did not work."
    ProblemCode.INBOX_FAILING.wire -> "Your mail could not be loaded."
    ProblemCode.MESSAGE_FAILING.wire -> "Messages would not open."
    ProblemCode.DOCUMENT_FAILING.wire -> "Documents would not open."
    else -> "Oumatjie stopped keeping count, because of a fault in the counting."
}

private fun times(count: Int) = if (count == 1) "once" else "$count times"
private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
private fun JsonObject.number(name: String) = getValue(name).jsonPrimitive.int
