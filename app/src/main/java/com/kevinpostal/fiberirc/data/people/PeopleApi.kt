package com.kevinpostal.fiberirc.data.people

import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.api.SiteApiError
import com.kevinpostal.fiberirc.data.api.SiteJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** One friend row (`GET /api/friends`): `account`/`lastOnlineAt` are `""`/`0` when unknown. */
@Serializable
data class Friend(
    val id: String,
    val networkId: String,
    val nick: String,
    val createdAt: Long,
    val account: String = "",
    val lastOnlineAt: Long = 0L,
)

/** One stored contact (`GET /api/contacts`): a note and/or a shared `personId` link. */
@Serializable
data class Contact(
    val networkId: String,
    val nick: String,
    val personId: String,
    val note: String = "",
    val updatedAt: Long = 0L,
)

/** A dial candidate (`{networkId,nick}`). */
@Serializable
data class ContactRef(val networkId: String, val nick: String)

/** Server `{"error":code}` values of the friends/contacts calls. */
enum class FriendError {
    ALREADY_FRIEND, FRIENDS_LIMIT, NETWORK_NOT_FOUND, BAD_NICK, NOTE_TOO_LONG, SAME_CONTACT, FAILED,
}

/** A friends/contacts call the server refused, with its stable [error] code. */
class FriendException(val error: FriendError, message: String) : Exception(message)

/**
 * Friends and contacts over [SiteApi.getJson]/`postJson`/`request`/`deletePath` (contracts: friends live on
 * production today). Server error codes map to [FriendError]; anything else (401 session loss, transport
 * failures) propagates as-is.
 */
class PeopleApi(private val site: SiteApi) {
    suspend fun friends(): List<Friend> =
        SiteJson.decodeFromJsonElement(FriendListSerializer,
            site.getJson("api/friends").getOrThrow().jsonObject.getValue("friends"))

    /** Adds `nick` on `networkId`; the second value is the server's `monitored` flag. */
    suspend fun addFriend(networkId: String, nick: String): Pair<Friend, Boolean> {
        val body = site.postJson("api/friends", SiteJson.encodeToJsonElement(
            ContactRef.serializer(), ContactRef(networkId, nick))).getOrThrow().jsonObject
        val friend = SiteJson.decodeFromJsonElement(Friend.serializer(), body.getValue("friend"))
        val monitored = (body["monitored"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false
        return friend to monitored
    }

    suspend fun patchFriend(id: String, account: String? = null, lastOnlineAt: Long? = null): Friend {
        val fields = buildMap<String, String> {
            account?.let { put("account", it) }
            lastOnlineAt?.let { put("lastOnlineAt", it.toString()) }
        }
        // PATCH with string fields only mirrors the D shape (`account`, `lastOnlineAt` as JSON values).
        val body = buildJsonPatch(fields)
        return SiteJson.decodeFromJsonElement(Friend.serializer(),
            site.request("PATCH", listOf("api", "friends", id), body = body).getOrThrow()
                .jsonObject.getValue("friend"))
    }

    suspend fun removeFriend(id: String) {
        site.deletePath(listOf("api", "friends", id)).getOrThrow()
    }

    suspend fun contacts(): List<Contact> =
        SiteJson.decodeFromJsonElement(ContactListSerializer,
            site.getJson("api/contacts").getOrThrow().jsonObject.getValue("contacts"))

    suspend fun setContactNote(networkId: String, nick: String, note: String): Contact =
        SiteJson.decodeFromJsonElement(Contact.serializer(), site.postJson("api/contacts/note",
            SiteJson.encodeToJsonElement(ContactNoteBody.serializer(), ContactNoteBody(networkId, nick, note)))
            .getOrThrow().jsonObject.getValue("contact"))

    suspend fun linkContacts(a: ContactRef, b: ContactRef): List<Contact> =
        SiteJson.decodeFromJsonElement(ContactListSerializer, site.postJson("api/contacts/link",
            SiteJson.encodeToJsonElement(LinkBody.serializer(), LinkBody(a, b)))
            .getOrThrow().jsonObject.getValue("contacts"))

    suspend fun unlinkContact(networkId: String, nick: String): Contact =
        SiteJson.decodeFromJsonElement(Contact.serializer(), site.postJson("api/contacts/unlink",
            SiteJson.encodeToJsonElement(ContactRef.serializer(), ContactRef(networkId, nick)))
            .getOrThrow().jsonObject.getValue("contact"))

    companion object {
        private val FriendListSerializer = kotlinx.serialization.builtins.ListSerializer(Friend.serializer())
        private val ContactListSerializer = kotlinx.serialization.builtins.ListSerializer(Contact.serializer())
        @Serializable
        private data class ContactNoteBody(val networkId: String, val nick: String, val note: String)
        @Serializable
        private data class LinkBody(val a: ContactRef, val b: ContactRef)

        private fun buildJsonPatch(fields: Map<String, String>): kotlinx.serialization.json.JsonObject =
            kotlinx.serialization.json.buildJsonObject {
                for ((k, v) in fields) put(k, v.toLongOrNull()?.let { kotlinx.serialization.json.JsonPrimitive(it) }
                    ?: kotlinx.serialization.json.JsonPrimitive(v))
            }

        /** Maps a thrown [SiteApiError] to its stable [FriendError] code. */
        fun errorOf(e: Throwable): FriendError {
            val code: String? = when (e) {
                is SiteApiError.Conflict -> (e.body as? JsonObject)?.get("error")
                    ?.let { (it as? JsonPrimitive)?.contentOrNull }
                is SiteApiError.Message -> e.text
                else -> null
            }
            return when (code) {
                "already_friend" -> FriendError.ALREADY_FRIEND
                "friends_limit" -> FriendError.FRIENDS_LIMIT
                "network_not_found" -> FriendError.NETWORK_NOT_FOUND
                "bad_request", "invalid_nick" -> FriendError.BAD_NICK
                "note_too_long" -> FriendError.NOTE_TOO_LONG
                "same_contact" -> FriendError.SAME_CONTACT
                else -> FriendError.FAILED
            }
        }
    }
}

/** Runs `block`, mapping a server refusal to [FriendException]; session/transport failures pass through. */
suspend fun <T> PeopleApi.guarded(block: suspend PeopleApi.() -> T): T {
    try {
        return block()
    } catch (e: SiteApiError) {
        throw FriendException(PeopleApi.errorOf(e), e.message ?: "Request failed")
    }
}
