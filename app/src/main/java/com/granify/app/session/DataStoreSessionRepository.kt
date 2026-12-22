package com.granify.app.session

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

private val Context.sessionDataStore by preferencesDataStore(name = "oumatjie_session")

/** DataStore-backed [SessionRepository] — see that interface for why this is split out. */
class DataStoreSessionRepository(private val context: Context) : SessionRepository {
    override suspend fun hasSignedInBefore(): Boolean {
        val prefs = context.sessionDataStore.data.first()
        return prefs[HAS_SIGNED_IN_KEY] ?: false
    }

    override suspend fun rememberedAccountEmail(): String? =
        context.sessionDataStore.data.first()[ACCOUNT_EMAIL_KEY]?.takeIf { it.isNotBlank() }

    override suspend fun recordSignedIn(accountEmail: String) {
        context.sessionDataStore.edit { prefs ->
            prefs[HAS_SIGNED_IN_KEY] = true
            prefs[ACCOUNT_EMAIL_KEY] = accountEmail
        }
    }

    override suspend fun clear() {
        context.sessionDataStore.edit { prefs ->
            prefs.remove(HAS_SIGNED_IN_KEY)
            prefs.remove(ACCOUNT_EMAIL_KEY)
        }
    }

    private companion object {
        val HAS_SIGNED_IN_KEY = booleanPreferencesKey("has_signed_in_before")
        val ACCOUNT_EMAIL_KEY = stringPreferencesKey("account_email")
    }
}
