package com.granify.app.session

/**
 * Remembers *that* the user previously completed Google sign-in, and *which* verified Google
 * account it was. Never a token, never a password. [com.granify.app.auth.GoogleAuthManager.authorize]
 * silently re-grants already-approved scopes with no UI, so this is enough for
 * [SessionViewModel] to attempt a silent re-authorize on cold start and skip the sign-in
 * screen. The remembered address is not cosmetic: the silent restore verifies the profile it
 * gets back against it, so a cold start can never silently adopt a different account's mail
 * (an identity without a match ends the session instead — fail closed).
 *
 * See docs/ROADMAP.md's retrospective, "Session persistence was deferred too readily", and
 * docs/DECISIONS.md for why this exists as an interface (a plain DataStore-backed class would
 * need a real [android.content.Context] to unit test, which this project's JVM unit tests
 * deliberately avoid — see docs/DECISIONS.md, "AttachmentDownloader returns String" for the
 * same reasoning applied elsewhere). [DataStoreSessionRepository] is the real implementation;
 * tests use a plain in-memory fake.
 */
interface SessionRepository {
    suspend fun hasSignedInBefore(): Boolean

    /** The verified account the last successful sign-in belonged to, or null if unknown. */
    suspend fun rememberedAccountEmail(): String?

    suspend fun recordSignedIn(accountEmail: String)
    suspend fun clear()
}
