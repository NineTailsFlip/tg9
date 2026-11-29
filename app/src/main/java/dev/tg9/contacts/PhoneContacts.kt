package dev.tg9.contacts

import android.Manifest
import android.content.ContentProviderOperation
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts

/** The phone's own contacts (ContactsProvider), where C9 and P9 look. Off the main thread. */
object PhoneContacts {
    val PERMISSIONS = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    /** People per provider batch: three rows each, well under its limit. */
    private const val BATCH = 100

    fun granted(context: Context): Boolean =
        PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** Every number the phone has, as written. */
    fun numbers(context: Context): List<String> {
        val numbers = mutableListOf<String>()
        context.contentResolver.query(Phone.CONTENT_URI, arrayOf(Phone.NUMBER), null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) cursor.getString(0)?.let(numbers::add)
        }
        return numbers
    }

    /** Adds [people] as contacts on the phone itself (no account), each with its name and mobile
     *  number; how many were added. */
    fun add(context: Context, people: List<Person>): Int {
        var added = 0
        for (batch in people.chunked(BATCH)) {
            val ops = ArrayList<ContentProviderOperation>(batch.size * 3)
            for (person in batch) {
                val rawContact = ops.size
                ops += ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                    .withValue(RawContacts.ACCOUNT_TYPE, null)
                    .withValue(RawContacts.ACCOUNT_NAME, null)
                    .build()
                ops += ContentProviderOperation.newInsert(Data.CONTENT_URI)
                    .withValueBackReference(Data.RAW_CONTACT_ID, rawContact)
                    .withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(StructuredName.GIVEN_NAME, person.firstName.ifBlank { "+${person.phone}" })
                    .withValue(StructuredName.FAMILY_NAME, person.lastName.ifBlank { null })
                    .build()
                ops += ContentProviderOperation.newInsert(Data.CONTENT_URI)
                    .withValueBackReference(Data.RAW_CONTACT_ID, rawContact)
                    .withValue(Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                    .withValue(Phone.NUMBER, "+${person.phone}")
                    .withValue(Phone.TYPE, Phone.TYPE_MOBILE)
                    .build()
            }
            context.contentResolver.applyBatch(android.provider.ContactsContract.AUTHORITY, ops)
            added += batch.size
        }
        return added
    }
}
