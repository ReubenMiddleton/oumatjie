package com.granify.app.data.senders

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import java.security.MessageDigest

private val Context.knownSendersDataStore by preferencesDataStore(name = "oumatjie_known_senders")

/** DataStore-backed [KnownSendersRepository] — see that interface for the design reasoning. */
class DataStoreKnownSendersRepository(private val context: Context, accountEmail: String?) : KnownSendersRepository {
    private val key = stringSetPreferencesKey(knownSendersKey(accountEmail))

    override suspend fun isFirstContact(address: String): Boolean {
        if (address.isBlank()) return false
        val known = context.knownSendersDataStore.data.first()[key] ?: emptySet()
        return address.lowercase() !in known
    }

    override suspend fun recordSeen(addresses: Collection<String>) {
        val normalized = addresses.filter { it.isNotBlank() }.map { it.lowercase() }.toSet()
        if (normalized.isEmpty()) return
        context.knownSendersDataStore.edit { prefs ->
            prefs[key] = (prefs[key] ?: emptySet()) + normalized
        }
    }
}

/**
 * One list per account: a sender one account knows is still a first contact for another. The
 * account is hashed, so signing out does not leave its address behind in a key name.
 */
internal fun knownSendersKey(accountEmail: String?): String {
    val base = "known_sender_addresses"
    if (accountEmail == null) return base
    val digest = MessageDigest.getInstance("SHA-256").digest(accountEmail.lowercase().encodeToByteArray())
    return base + "_" + digest.joinToString("") { "%02x".format(it) }
}
