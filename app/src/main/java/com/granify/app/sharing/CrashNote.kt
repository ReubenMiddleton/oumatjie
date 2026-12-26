package com.granify.app.sharing

import kotlinx.serialization.Serializable

/** What the crash handler writes down. Never the exception's message, which can hold anything. */
@Serializable
internal data class CrashNote(
    val day: String,
    /** The app crashed before it could draw its first screen. */
    val isStart: Boolean,
    val type: String? = null,
    /** Code locations. Empty when withheld. */
    val at: List<String> = emptyList(),
    val screen: String? = null,
    val lastTask: String? = null,
)

/** What was happening, kept in memory so the crash handler can read it without any work. */
internal class CrashContext {
    @Volatile var screen: ScreenCode? = null

    @Volatile var lastTask: TaskCode? = null

    @Volatile var isMailOpen = false

    @Volatile var isDemo = false

    @Volatile var isScreenDrawn = false
}

/**
 * Reduces [failure] to its kind and code locations. Where it happened is withheld when a message
 * was open, or when the crash passed through code that handles mail or documents: the location
 * alone could then say something about that message.
 */
internal fun crashNote(failure: Throwable, context: CrashContext, day: String): CrashNote {
    val chain = generateSequence(failure) { it.cause }.take(MAX_CAUSES).toList()
    val note = CrashNote(day = day, isStart = !context.isScreenDrawn, type = allowedType(chain.last()))
    val touchesMail = chain.flatMap { it.stackTrace.asList() }
        .any { frame -> MAIL_CODE.any(frame.className::startsWith) }
    if (context.isMailOpen || touchesMail) return note
    return note.copy(
        at = locationsOf(chain.last()),
        screen = context.screen?.wire,
        lastTask = context.lastTask?.wire,
    )
}

private fun allowedType(failure: Throwable): String? =
    failure.javaClass.name.takeIf { name -> TYPE.matches(name) && ALLOWED_CODE.any(name::startsWith) }

/** Where it broke, then the nearest places in Oumatjie's own code. */
private fun locationsOf(failure: Throwable): List<String> {
    val places = failure.stackTrace
        .filter { frame -> ALLOWED_CODE.any(frame.className::startsWith) }
        .map { "${it.className}.${it.methodName}:${it.lineNumber.coerceAtLeast(0)}" }
        .filter(LOCATION::matches)
    val own = places.filter { it.startsWith(OWN_CODE) }
    return (places.take(FRAMEWORK_PLACES) + own).distinct().take(MAX_PLACES)
}

private const val OWN_CODE = "com.granify.app."
private const val MAX_CAUSES = 10
private const val FRAMEWORK_PLACES = 2
private const val MAX_PLACES = 8

private val ALLOWED_CODE = listOf(
    OWN_CODE, "android.", "androidx.", "java.", "javax.", "kotlin.", "kotlinx.", "okhttp3.", "retrofit2.",
    "com.google.android.gms.",
)
private val MAIL_CODE = listOf(
    "com.granify.app.ui.mail.",
    "com.granify.app.data.gmail.",
    "com.granify.app.data.attachments.",
    "com.granify.app.data.categories.",
    "com.granify.app.ai.",
    "com.granify.app.pdf.",
    "androidx.pdf.",
)

// The receiver checks the same two patterns (receiver/src/schema.js).
private val TYPE = Regex("""[A-Za-z][\w$]*(\.[A-Za-z][\w$]*){1,12}""")
private val LOCATION = Regex("""[A-Za-z][\w$]*(\.[A-Za-z][\w$-]*){1,12}\.[\w$<>-]{1,100}:\d{1,6}""")
