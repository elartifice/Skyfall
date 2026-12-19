package dev.skyfall.access

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.DisplayNameSources
import android.provider.ContactsContract.RawContacts
import dev.skyfall.core.SpokenContacts
import dev.skyfall.core.SpokenContacts.Person
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Per-request local lookup. Never cache a contact, query phone values or log provider errors. */
class DeviceContacts(
    private val context: Context,
    private val stopped: () -> Boolean = { false },
) {
    private val resolver get() = context.contentResolver

    /** A null result means the provider was unavailable, distinct from a successful empty search. */
    suspend fun candidates(spoken: String): List<Person>? = candidates(spoken, opening = false)

    suspend fun openingCandidates(spoken: String): List<Person>? = candidates(spoken, opening = true)

    private suspend fun candidates(spoken: String, opening: Boolean): List<Person>? = read {
        if (!SpokenContacts.validName(spoken)) return@read emptyList()
        val people = mutableListOf<Person>()
        resolver.query(Contacts.CONTENT_URI, NAME_COLUMNS, NAMED_PHONE, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                if (stopped()) return@read null
                val name = cursor.getString(1) ?: continue
                people += Person(cursor.getLong(0), name)
            }
        } ?: return@read null
        if (opening) SpokenContacts.openingCandidates(spoken, people) else SpokenContacts.candidates(spoken, people)
    }

    /** An aggregate ID is only useful for this choice. Reject renamed, merged or removed rows. */
    suspend fun isCurrent(person: Person): Boolean = read { current(person) } == true

    private fun current(person: Person): Boolean {
        if (person.id <= 0 || person.name.isBlank()) return false
        val uri = ContentUris.withAppendedId(Contacts.CONTENT_URI, person.id)
        return resolver.query(uri, NAME_COLUMNS, NAMED_PHONE, null, null)?.use { cursor ->
            cursor.moveToFirst() && cursor.getLong(0) == person.id &&
                cursor.getString(1) == person.name && !cursor.moveToNext()
        } == true
    }

    /**
     * Only request that WhatsApp view its own profile row. This is not a send operation.
     * The caller still has to verify the resulting conversation before any draft.
     */
    suspend fun openWhatsApp(person: Person): Boolean {
        if (context !is AccessibilityService && context !is Activity) return false
        val intent = read {
            if (!current(person)) return@read null
            val id = profileRow(person) ?: return@read null
            val uri = ContentUris.withAppendedId(Data.CONTENT_URI, id)
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, PROFILE).setPackage(WHATSAPP)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val flags = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.GET_RESOLVED_FILTER
            val resolved = context.packageManager.resolveActivity(view, flags) ?: return@read null
            val handler = resolved.activityInfo ?: return@read null
            val filter = resolved.filter ?: return@read null
            if (!handler.enabled || !handler.exported || handler.packageName != WHATSAPP ||
                (0 until filter.countDataTypes()).none { filter.getDataType(it) == PROFILE }) return@read null
            view
        } ?: return false
        return withContext(Dispatchers.Main.immediate) {
            if (context is Activity && (context.isFinishing || context.isDestroyed)) return@withContext false
            if (stopped() || !hasPermission()) return@withContext false
            try {
                context.startActivity(intent)
                true
            } catch (_: RuntimeException) {
                false
            }
        }
    }

    private fun profileRow(person: Person): Long? {
        val selection = "${Data.CONTACT_ID} = ? AND ${Data.MIMETYPE} = ? AND ${RawContacts.ACCOUNT_TYPE} = ?"
        val args = arrayOf(person.id.toString(), PROFILE, WHATSAPP)
        return resolver.query(Data.CONTENT_URI, arrayOf(Data._ID), selection, args, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            cursor.getLong(0).takeIf { it > 0 && !cursor.moveToNext() }
        }
    }

    private fun hasPermission() =
        context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    private suspend fun <T> read(query: () -> T?): T? = withContext(Dispatchers.IO) {
        if (stopped() || !hasPermission()) return@withContext null
        try {
            val result = query()
            currentCoroutineContext().ensureActive()
            if (stopped() || !hasPermission()) null else result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            null
        }
    }

    private companion object {
        const val WHATSAPP = "com.whatsapp"
        const val PROFILE = "vnd.android.cursor.item/vnd.com.whatsapp.profile"
        val NAME_COLUMNS = arrayOf(Contacts._ID, Contacts.DISPLAY_NAME_PRIMARY)
        // Avoid name fallbacks derived from an email address or phone number.
        val NAMED_PHONE = "${Contacts.HAS_PHONE_NUMBER} = 1 AND ${Contacts.DISPLAY_NAME_SOURCE} IN " +
            "(${DisplayNameSources.STRUCTURED_NAME},${DisplayNameSources.STRUCTURED_PHONETIC_NAME},${DisplayNameSources.NICKNAME})"
    }
}
