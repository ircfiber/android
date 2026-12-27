package com.kevinpostal.fiberirc.data.prefs

import com.kevinpostal.fiberirc.data.api.Me
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.api.SiteApiError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*

/** Voice shares the bouncer's persisted step. Replays never enroll a user or overwrite a completed tour. */
internal class WelcomeProgress {
    private val shown = MutableStateFlow<Int?>(null)
    val step = shown.asStateFlow()
    private var owner = ""
    private var version = -1L
    private var pending: Int? = null
    private var dismissed = false
    private var replay = false
    private var terminal = false
    private var generation = 0L

    fun reset() {
        generation++
        owner = ""
        version = -1
        pending = null
        shown.value = null
        dismissed = false
        replay = false
        terminal = false
    }

    private fun saved(index: Int) = if (index >= 5) index - 1 else index
    private fun display(index: Int) = if (index >= 5) index + 1 else index

    fun load(me: Me) {
        if (owner != me.id) { reset(); owner = me.id }
        if (me.impersonating || me.prefVersion < version) return
        adopt(me.welcomeTour ?: return, me.prefVersion)
    }

    private fun adopt(progress: JsonObject, revision: Long): Boolean {
        if (progress["version"] != JsonPrimitive(1)) return false
        val index = (progress["step"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..6 } ?: return false
        val status = (progress["status"] as? JsonPrimitive)?.content ?: return false
        if (status !in listOf("pending", "completed", "skipped")) return false
        if (revision < version || terminal && status == "pending") return true
        version = revision
        terminal = status != "pending"
        pending = index.takeUnless { terminal }
        if (!replay && !dismissed && shown.value?.let(::saved) != pending) shown.value = pending?.let(::display)
        return true
    }

    fun open() {
        dismissed = false
        replay = pending == null
        shown.value = pending?.let(::display) ?: 0
    }

    fun dismiss() { replay = false; dismissed = true; shown.value = null }

    fun continueLocally(index: Int, status: String) {
        replay = true
        if (status == "pending") shown.value = index else dismiss()
    }

    suspend fun advance(api: SiteApi, index: Int, status: String) {
        if (replay) return continueLocally(index, status)
        val target = saved(index)
        if (pending == null) return
        if (pending != target || status != "pending") {
            val current = generation
            val result = api.postJson("api/me/welcome-tour", buildJsonObject {
                put("step", target); put("status", status)
            }).getOrThrow() as? JsonObject ?: throw SiteApiError.Malformed
            if (generation != current) return
            val progress = result["welcomeTour"] as? JsonObject ?: throw SiteApiError.Malformed
            val revision = (result["prefVersion"] as? JsonPrimitive)?.longOrNull ?: throw SiteApiError.Malformed
            if (!adopt(progress, revision)) throw SiteApiError.Malformed
        }
        if (!dismissed && pending == target && status == "pending") shown.value = index
    }
}
