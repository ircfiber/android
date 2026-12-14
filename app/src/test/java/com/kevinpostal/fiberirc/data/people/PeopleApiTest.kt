package com.kevinpostal.fiberirc.data.people

import com.kevinpostal.fiberirc.data.api.SiteApiError
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

/** Server refusal codes map to their stable [FriendError] (session/transport failures pass through). */
class PeopleApiTest {
    private fun conflict(code: String) = SiteApiError.Conflict(
        buildJsonObject { put("error", code) },
    )

    @Test
    fun errorCodesMapToFriendErrors() {
        assertEquals(FriendError.ALREADY_FRIEND, PeopleApi.errorOf(conflict("already_friend")))
        assertEquals(FriendError.FRIENDS_LIMIT, PeopleApi.errorOf(conflict("friends_limit")))
        assertEquals(FriendError.NETWORK_NOT_FOUND, PeopleApi.errorOf(conflict("network_not_found")))
        assertEquals(FriendError.BAD_NICK, PeopleApi.errorOf(conflict("invalid_nick")))
        assertEquals(FriendError.BAD_NICK, PeopleApi.errorOf(conflict("bad_request")))
        assertEquals(FriendError.NOTE_TOO_LONG, PeopleApi.errorOf(conflict("note_too_long")))
        assertEquals(FriendError.SAME_CONTACT, PeopleApi.errorOf(conflict("same_contact")))
    }

    @Test
    fun unknownCodesAndTransportsFallThrough() {
        assertEquals(FriendError.FAILED, PeopleApi.errorOf(conflict("bogus_code")))
        assertEquals(FriendError.FAILED, PeopleApi.errorOf(SiteApiError.Message("nope")))
        assertEquals(FriendError.FAILED, PeopleApi.errorOf(SiteApiError.Unauthorized))
    }
}
