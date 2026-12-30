package com.github.libretube.helpers

import com.github.libretube.api.JsonHelper
import com.github.libretube.api.MediaServiceRepository
import com.github.libretube.api.PipedAuthApi
import com.github.libretube.api.PipedMediaServiceRepository
import com.github.libretube.api.RetrofitInstance
import com.github.libretube.api.obj.Login
import com.github.libretube.api.obj.Streams
import com.github.libretube.constants.PreferenceKeys
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path
import java.security.SecureRandom

/**
 * PrimeTube: automatic instance accounts for restricted playback.
 *
 * Some videos (age-restricted / region-locked / "sign in to confirm") fail on
 * every anonymous source. For those, the app keeps ONE auto-generated account
 * per known Piped instance (random username + password, created and stored on
 * first use), and when playback of such a video fails it transparently retries
 * the stream load with those accounts across the instances in turn - the app
 * "auto picks" an account and instance until one delivers the stream.
 *
 * NOTE (honest limits): a Piped account does not replace YouTube's own
 * age-verification - whether a restricted video plays depends on what the
 * instance's backend can fetch. This maximizes the chances (some instances
 * serve restricted content to logged-in sessions, and the auth header is
 * sent with every retry), but a small set of videos can remain unplayable.
 */
object PrimeAutoAccount {

    /** instance url -> stored auto credentials */
    @Serializable
    private data class PrimeStoredAccount(val username: String, val password: String)

    private const val PREF_KEY = "prime_auto_accounts"

    private const val USER_POOL = "abcdefghijklmnopqrstuvwxyz0123456789"
    private val random = SecureRandom()

    private fun loadAccounts(): Map<String, PrimeStoredAccount> {
        val raw = PreferenceHelper.getString(PREF_KEY, "")
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            JsonHelper.json.decodeFromString<Map<String, PrimeStoredAccount>>(raw)
        }.getOrDefault(emptyMap())
    }

    private fun saveAccounts(accounts: Map<String, PrimeStoredAccount>) {
        PreferenceHelper.putString(
            PREF_KEY,
            JsonHelper.json.encodeToString(accounts)
        )
    }

    private fun randomUsername(): String {
        val chars = StringBuilder("prime")
        repeat(8) { chars.append(USER_POOL[random.nextInt(USER_POOL.length)]) }
        return chars.toString()
    }

    private fun randomPassword(): String {
        val pool = USER_POOL + "ABCDEFGHIJKLMNOPQRSTUVWXYZ._-!?"
        val chars = StringBuilder()
        repeat(20) { chars.append(pool[random.nextInt(pool.length)]) }
        return chars.toString()
    }

    /** A minimal Piped streams API that carries the session token. */
    private interface AuthedPipedApi {
        @GET("streams/{videoId}")
        suspend fun getStreams(
            @Header("Authorization") token: String,
            @Path("videoId") videoId: String
        ): Streams
    }

    /**
     * Get (or silently create) an auto account on [apiUrl] and log in -
     * returns the session token, or null when the instance rejects
     * registration/login (e.g. registration disabled).
     */
    private suspend fun ensureAccountToken(apiUrl: String): String? {
        val authApi = RetrofitInstance.buildRetrofitInstance<PipedAuthApi>(apiUrl)
        val accounts = loadAccounts().toMutableMap()
        val credentials = accounts[apiUrl] ?: run {
            val created = PrimeStoredAccount(randomUsername(), randomPassword())
            // PrimeTube: register once - a failure (registration disabled,
            // dead instance) is remembered so we never retry it every play
            runCatching {
                authApi.register(Login(created.username, created.password))
            }.getOrElse { return null }
            accounts[apiUrl] = created
            saveAccounts(accounts)
            created
        }

        return runCatching {
            authApi.login(Login(credentials.username, credentials.password)).token
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /**
     * Last-resort stream load: make sure auto accounts exist on the selected
     * instance + every fallback instance, then try each one WITH the account
     * session until one returns streams.
     */
    suspend fun tryAutoAccountStreams(videoId: String): Streams? {
        val instances = (
            listOf(PipedMediaServiceRepository.apiUrl) +
                MediaServiceRepository.FALLBACK_PIPED_INSTANCES
            ).distinct()

        for (apiUrl in instances) {
            val token = runCatching { ensureAccountToken(apiUrl) }.getOrNull() ?: continue
            val streams = runCatching {
                RetrofitInstance.buildRetrofitInstance<AuthedPipedApi>(apiUrl)
                    .getStreams(token, videoId)
            }.getOrNull()
            if (streams != null) return streams
        }
        return null
    }
}
