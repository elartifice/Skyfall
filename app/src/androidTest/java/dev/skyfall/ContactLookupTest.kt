package dev.skyfall

import android.Manifest
import android.app.UiAutomation
import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.pm.PackageManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.skyfall.access.DeviceContacts
import dev.skyfall.core.SpokenContacts
import dev.skyfall.core.SpokenContacts.Person
import dev.skyfall.core.WhatsAppOpen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContactLookupTest {
    @Test
    fun androidWordBoundariesKeepAccentedNamesTogether() {
        val saved = listOf(Person(1, "Ana-María O’Neil"), Person(2, "Eric Lenz Pérez"))
        for ((words, expected) in listOf(
            "Find Ana-María O’Neil on WhatsApp" to saved[0],
            "Abre el chat de WhatsApp con Eric Lenz Pérez" to saved[1],
            "Open the WhatsApp chat with Erik Len Perez" to saved[1],
        )) {
            val name = requireNotNull(WhatsAppOpen.recipient(words, false))
            assertTrue(SpokenContacts.candidates(name, saved) == listOf(expected))
        }
    }

    @Test
    fun spokenNameReturnsRealContactIdsAndPreservesAmbiguity() {
        assumeTrue("Opt in with -e skyfallContactsFixture true",
            InstrumentationRegistry.getArguments().getString("skyfallContactsFixture") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        fun property(key: String) =
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("getprop $key"))
                .bufferedReader().use { it.readLine()?.trim().orEmpty() }
        val qemu = property("ro.boot.qemu") == "1" || property("ro.kernel.qemu") == "1"
        val avd = property("ro.boot.qemu.avd_name").ifBlank { property("ro.kernel.qemu.avd_name") }
        assumeTrue("Requires the skyfall-dev-fast emulator", qemu && avd == "skyfall-dev-fast")

        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        assumeTrue("Grant READ_CONTACTS to the debug app for this run",
            context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED)
        // A demo address book may already exist. Never merge with, update or remove
        // another fixture. Reject both name and number collisions before inserting.
        fun localCount() = resolver.query(
            RawContacts.CONTENT_URI, arrayOf(RawContacts._ID), "${RawContacts.DELETED} = 0", null, null,
        )?.use { it.count }
        val originalCount = requireNotNull(localCount())
        val phoneLookup = ContactsContract.PhoneLookup.CONTENT_FILTER_URI
        for (number in listOf("+12025550181", "+12025550182")) {
            assumeTrue("Fixture number is already in use", resolver.query(
                Uri.withAppendedPath(phoneLookup, Uri.encode(number)),
                arrayOf(ContactsContract.PhoneLookup._ID), null, null, null,
            )?.use { !it.moveToFirst() } == true)
        }
        val lookup = DeviceContacts(context)
        val spoken = "Erik Len Perez"
        runBlocking {
            assumeTrue("Fixture name is already in use", lookup.openingCandidates("Eric")?.isEmpty() == true)
            withContact(automation, resolver, "Eric Lenz Pérez", "+12025550181") { first ->
                assertTrue("Expected a single match with the provider's ID and accented label",
                    lookup.candidates(spoken) == listOf(first))
                for (request in listOf("Eric", "Erik", "Eric Lenz", "Erik Len", "Eric Perez", "Erik Len Perez")) {
                    assertTrue("Expected a single match for $request", lookup.openingCandidates(request) == listOf(first))
                }
                assertTrue(lookup.isCurrent(first))
                assertFalse(lookup.isCurrent(first.copy(name = spoken)))

                withContact(automation, resolver, "Erik Len Perez", "+12025550182") { second ->
                    assertTrue("The provider merged the two test records", first.id != second.id)
                    val choices = checkNotNull(lookup.candidates(spoken)) { "Contact lookup unavailable" }
                    assertTrue("Both identities must survive an exact spelling collision",
                        choices.size == 2 && choices.toSet() == setOf(first, second))
                    assertTrue(lookup.openingCandidates("Eric")?.toSet() == setOf(first, second))
                    assertTrue(lookup.isCurrent(second))
                    second
                }.let { removed ->
                    assertFalse("A removed contact must fail revalidation", lookup.isCurrent(removed))
                    assertTrue(lookup.candidates(spoken) == listOf(first))
                }
            }
            assertTrue("The original address book count must be unchanged", originalCount == localCount())
            assertTrue("Test contacts should have been removed", lookup.candidates(spoken) == emptyList<Person>())
        }
    }

    private suspend fun <T> withContact(
        automation: UiAutomation,
        resolver: ContentResolver,
        name: String,
        phone: String,
        test: suspend (Person) -> T,
    ): T {
        val operations = arrayListOf(
            ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                .withValue(RawContacts.ACCOUNT_TYPE, null)
                .withValue(RawContacts.ACCOUNT_NAME, null)
                .build(),
            ContentProviderOperation.newInsert(Data.CONTENT_URI)
                .withValueBackReference(Data.RAW_CONTACT_ID, 0)
                .withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                .withValue(StructuredName.DISPLAY_NAME, name)
                .build(),
            ContentProviderOperation.newInsert(Data.CONTENT_URI)
                .withValueBackReference(Data.RAW_CONTACT_ID, 0)
                .withValue(Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                .withValue(Phone.NUMBER, phone)
                .withValue(Phone.TYPE, Phone.TYPE_MOBILE)
                .build(),
        )
        val rawUri = withWritePermission(automation) {
            checkNotNull(resolver.applyBatch(ContactsContract.AUTHORITY, operations).first().uri)
        }
        try {
            // DeviceContacts returns the aggregate ID. Cleanup must use only the raw row we inserted.
            val contactId = resolver.query(rawUri, arrayOf(RawContacts.CONTACT_ID), null, null, null)?.use {
                check(it.moveToFirst() && !it.isNull(0))
                it.getLong(0)
            }
            return test(Person(checkNotNull(contactId), name))
        } finally {
            val count = withWritePermission(automation) { resolver.delete(rawUri, null, null) }
            check(count == 1) { "Could not remove exactly one local test record" }
        }
    }

    private fun <T> withWritePermission(automation: UiAutomation, action: () -> T): T {
        automation.adoptShellPermissionIdentity(Manifest.permission.WRITE_CONTACTS)
        return try {
            action()
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }
}
