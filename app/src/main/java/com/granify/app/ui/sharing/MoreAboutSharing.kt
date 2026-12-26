package com.granify.app.ui.sharing

/** Stands for the name of the person who receives the reports. */
internal const val NAME = "{name}"

/**
 * The full explanation behind "More about this". It covers what South African law (POPIA, sections
 * 18 and 72) says a person must be told, and lists everything a report can hold. Keep it true to
 * `sharing/ReportFormat.kt`, and raise `Sharing.CONSENT_WORDING` when it changes.
 */
internal val MORE_ABOUT: List<Pair<String, List<String>>> = listOf(
    "Why" to listOf(
        "The reports help {name} find and fix problems, so that you do not have to notice and explain them. " +
            "Sharing is your choice. Nothing is lost if you say no.",
    ),
    "What a report says" to listOf(
        "The date, how often you opened Oumatjie, and how often it stopped working or was slow to respond.",
        "How often signing in, getting your mail, opening a message and opening a document worked or did not work, " +
            "and a short reason such as \"no internet\" or an error number from Google.",
        "A random number for this phone, the versions of Oumatjie and Android, whether the phone is " +
            "almost full, and how many counts were missed because the phone was busy.",
        "If Oumatjie stops working: the kind of fault, where in Oumatjie's own instructions it happened, which " +
            "screen was open and what it was doing last. If a message was open, only the kind of fault.",
        "For example: \"3 February. Opened 3 times. Getting your mail: worked 3 times, not finished once. " +
            "Opening a message: worked 6 times.\"",
    ),
    "Who receives it" to listOf(
        "{name}, and two companies that handle it for {name}: Cloudflare, which stores the reports, and the " +
            "company that provides {name}'s email, which receives a short alert when there is a problem.",
    ),
    "Where it goes" to listOf(
        "The reports are stored in the European Union, which has strong privacy laws. Cloudflare is an American " +
            "company and may handle them in other countries on the way. It has agreed in writing to protect them. " +
            "The laws in those countries may not protect you in the same way as South African law does.",
    ),
    "How long it is kept" to listOf(
        "Reports are deleted after 90 days, and backup copies within 7 more days. Alert emails stay in {name}'s " +
            "mailbox until {name} deletes them. A note of the date you agreed, and the date you stopped, is kept " +
            "for one year after you stop.",
    ),
    "Your rights" to listOf(
        "You may ask to see the reports, have them corrected or deleted, or object to them. You can stop, and " +
            "delete everything that was sent, in Settings at any time.",
    ),
)

internal const val REGULATOR =
    "If you are unhappy with how this is handled, you may complain to the Information Regulator of South Africa: " +
        "inforegulator.org.za, or POPIAComplaints@inforegulator.org.za."
