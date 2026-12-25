package io.github.nativra.permissions

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
actual fun rememberContactPickerLauncher(onResult: (ContactPickerResult) -> Unit): ContactPickerLauncher {
    val context = LocalContext.current
    val callback by rememberUpdatedState(onResult)
    val scope = rememberCoroutineScope()
    val pickerPending = rememberSaveable { mutableStateOf(false) }
    val readingContact = remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickContact()) { uri ->
        if (!pickerPending.value) return@rememberLauncherForActivityResult
        pickerPending.value = false
        if (uri == null) {
            callback(ContactPickerResult.Cancelled)
            return@rememberLauncherForActivityResult
        }
        readingContact.value = true
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) { readContactPickerResult(context, uri) }
            } finally {
                readingContact.value = false
            }
            callback(result)
        }
    }
    return remember(picker) {
        object : ContactPickerLauncher {
            override val capabilities = ContactPickerCapabilities(canPickContact = true)

            override fun launch() {
                if (pickerPending.value || readingContact.value) return
                pickerPending.value = true
                val result = try {
                    picker.launch(null)
                    return
                } catch (_: ActivityNotFoundException) {
                    ContactPickerResult.Unsupported("No system contacts picker is available")
                } catch (failure: Exception) {
                    ContactPickerResult.Error("Could not open the contacts picker", failure)
                }
                pickerPending.value = false
                callback(result)
            }
        }
    }
}

internal fun readContactPickerResult(context: Context, uri: Uri): ContactPickerResult = try {
    val canReadContacts = context.checkSelfPermission(Manifest.permission.READ_CONTACTS) ==
        PackageManager.PERMISSION_GRANTED
    ContactPickerResult.Success(readPickedContact(context.contentResolver, uri, canReadContacts))
} catch (cancellation: CancellationException) {
    throw cancellation
} catch (failure: Exception) {
    ContactPickerResult.Error("Could not read the selected contact", failure)
}

internal fun readPickedContact(resolver: ContentResolver, uri: Uri, canReadContacts: Boolean): PickedContact {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT && uri.authority == ContactsContract.AUTHORITY &&
        uri.isContactItem()
    ) {
        "The picker returned an invalid contacts URI"
    }
    val contact = resolver.query(uri, arrayOf(Contacts._ID, Contacts.DISPLAY_NAME), null, null, null)?.use {
        check(it.moveToFirst()) { "The selected contact is no longer available" }
        PickedContact(it.getString(0), it.getString(1), emptyList(), emptyList())
    } ?: error("The selected contact is no longer available")

    // The grant covers the returned URI. Some providers also allow its entity URI.
    val scoped = readOptionalContactData(resolver, uri.buildUpon().appendPath(Contacts.Entity.CONTENT_DIRECTORY).build())
    if (scoped != null && (scoped.first.isNotEmpty() || scoped.second.isNotEmpty())) {
        return contact.copy(phoneNumbers = scoped.first, emails = scoped.second)
    }
    val id = contact.id ?: return contact
    if (!canReadContacts) return contact
    val data = readOptionalContactData(resolver, Data.CONTENT_URI, "${Data.CONTACT_ID} = ?", arrayOf(id))
        ?: return contact
    return contact.copy(phoneNumbers = data.first, emails = data.second)
}

private fun Uri.isContactItem(): Boolean {
    val segments = pathSegments
    if (segments.firstOrNull() != Contacts.CONTENT_URI.lastPathSegment) return false
    return when (segments.getOrNull(1)) {
        "lookup" -> segments.size in 3..4 && (segments.size == 3 || segments[3].toLongOrNull() != null)
        else -> segments.size == 2 && segments[1].toLongOrNull() != null
    }
}

private fun readOptionalContactData(
    resolver: ContentResolver,
    uri: Uri,
    selection: String? = null,
    arguments: Array<String>? = null,
): Pair<List<String>, List<String>>? {
    val phones = linkedSetOf<String>()
    val emails = linkedSetOf<String>()
    try {
        resolver.query(uri, arrayOf(Data.MIMETYPE, Data.DATA1), selection, arguments, null)?.use {
            while (it.moveToNext()) {
                val value = it.getString(1)?.takeIf(String::isNotBlank) ?: continue
                when (it.getString(0)) {
                    Phone.CONTENT_ITEM_TYPE -> phones.add(value)
                    Email.CONTENT_ITEM_TYPE -> emails.add(value)
                }
            }
        } ?: return null
    } catch (_: SecurityException) {
        return null
    } catch (_: IllegalArgumentException) {
        // Providers may support the granted contact URI without the entity route.
        return null
    }
    return phones.toList() to emails.toList()
}
