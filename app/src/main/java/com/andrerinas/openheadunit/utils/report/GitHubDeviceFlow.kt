package com.andrerinas.openheadunit.utils.report

import org.json.JSONException
import org.json.JSONObject

/**
 * GitHub's OAuth device flow, read apart from the network so every answer can be tested.
 *
 * The car never holds a secret: the person sending a report signs in on their phone, types the
 * short code this flow hands out, and GitHub gives the car a sign-in limited to creating gists.
 * See https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/authorizing-oauth-apps#device-flow
 */
object GitHubDeviceFlow {
    const val DEVICE_CODE_URL = "https://github.com/login/device/code"
    const val ACCESS_URL = "https://github.com/login/oauth/access_token"
    const val GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"
    const val SCOPE = "gist"
    const val DEFAULT_VERIFICATION_URI = "https://github.com/login/device"

    /** GitHub's defaults when an answer leaves them out. */
    private const val DEFAULT_EXPIRES_IN = 900
    private const val DEFAULT_INTERVAL = 5

    /** What the phone needs to finish signing in, and how the car waits for it. */
    data class DeviceCode(
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val expiresInSeconds: Int,
        val intervalSeconds: Int,
    ) {
        /** Never print the codes: they are what lets a phone finish this sign-in. */
        override fun toString() = "DeviceCode(expires in ${expiresInSeconds}s, interval ${intervalSeconds}s)"
    }

    /** Why a sign-in stopped. */
    enum class Failure {
        /** This build's client ID is unknown, or its app does not allow the device flow. */
        NOT_SET_UP,
        /** The code ran out before it was entered. */
        EXPIRED,
        /** The person cancelled on GitHub. */
        DENIED,
        /** Anything else GitHub answered. */
        UNEXPECTED,
    }

    sealed class CodeResult {
        data class Ok(val code: DeviceCode) : CodeResult()
        /** [detail] is safe to log and to show: it never holds a code. */
        data class Failed(val failure: Failure, val detail: String) : CodeResult()
    }

    sealed class PollResult {
        data class Granted(val credential: String, val scopes: String) : PollResult() {
            override fun toString() = "Granted(scopes=$scopes)"
        }
        /** The code has not been entered yet; ask again after the same interval. */
        object Pending : PollResult()
        /** Asked too often; wait [intervalSeconds] between requests from now on. */
        data class SlowDown(val intervalSeconds: Int) : PollResult()
        /** [detail] is safe to log and to show. */
        data class Failed(val failure: Failure, val detail: String) : PollResult()
    }

    fun deviceCodeForm(clientId: String) = linkedMapOf("client_id" to clientId, "scope" to SCOPE)

    fun pollForm(clientId: String, deviceCode: String) =
        linkedMapOf("client_id" to clientId, "device_code" to deviceCode, "grant_type" to GRANT_TYPE)

    /** Reads the answer to [DEVICE_CODE_URL]. */
    fun parseDeviceCode(status: Int, body: String): CodeResult {
        // An unknown client ID answers 404 {"error":"Not Found"} on both endpoints (seen 2026-12-02).
        if (status == 404) return CodeResult.Failed(Failure.NOT_SET_UP, "client ID not found (HTTP 404)")
        val json = parse(body) ?: return CodeResult.Failed(Failure.UNEXPECTED, "unreadable answer (HTTP $status)")
        val error = json.optString("error")
        if (error.isNotEmpty()) {
            val failure = failureOf(error)
            return CodeResult.Failed(failure, describe(error))
        }
        if (status !in 200..299) return CodeResult.Failed(Failure.UNEXPECTED, "HTTP $status")
        val deviceCode = json.optString("device_code")
        val userCode = json.optString("user_code")
        if (deviceCode.isEmpty() || userCode.isEmpty()) {
            return CodeResult.Failed(Failure.UNEXPECTED, "answer without a code (HTTP $status)")
        }
        val uri = json.optString("verification_uri").takeIf { it.startsWith("https://") } ?: DEFAULT_VERIFICATION_URI
        return CodeResult.Ok(DeviceCode(
            deviceCode = deviceCode,
            userCode = userCode,
            verificationUri = uri,
            expiresInSeconds = json.optInt("expires_in", DEFAULT_EXPIRES_IN).takeIf { it > 0 } ?: DEFAULT_EXPIRES_IN,
            intervalSeconds = json.optInt("interval", DEFAULT_INTERVAL).coerceAtLeast(1),
        ))
    }

    /** Reads one answer to [ACCESS_URL]; [currentInterval] is the wait in use, in seconds. */
    fun parsePoll(status: Int, body: String, currentInterval: Int): PollResult {
        if (status == 404) return PollResult.Failed(Failure.NOT_SET_UP, "client ID not found (HTTP 404)")
        val json = parse(body) ?: return PollResult.Failed(Failure.UNEXPECTED, "unreadable answer (HTTP $status)")
        val credential = json.optString("access_token")
        if (credential.isNotEmpty()) return PollResult.Granted(credential, json.optString("scope"))
        val error = json.optString("error")
        return when (error) {
            "" -> PollResult.Failed(Failure.UNEXPECTED, "answer without a sign-in (HTTP $status)")
            "authorization_pending" -> PollResult.Pending
            // GitHub sends the new interval with slow_down; it is always 5 s more than before.
            "slow_down" -> PollResult.SlowDown(maxOf(json.optInt("interval", 0), currentInterval + 5))
            else -> PollResult.Failed(failureOf(error), describe(error))
        }
    }

    private fun failureOf(error: String): Failure = when (error) {
        "expired_token", "token_expired", "incorrect_device_code" -> Failure.EXPIRED
        "access_denied" -> Failure.DENIED
        "incorrect_client_credentials", "device_flow_disabled", "unsupported_grant_type", "Not Found" -> Failure.NOT_SET_UP
        else -> Failure.UNEXPECTED
    }

    /**
     * Plain words for an error code. Log text must not name the kinds of secrets the diagnostic
     * report filters, and GitHub's own codes do ("expired_token"), so they are never passed through.
     */
    private fun describe(error: String): String = when (error) {
        "expired_token", "token_expired" -> "code expired"
        "incorrect_device_code" -> "code not recognised"
        "access_denied" -> "access denied"
        "incorrect_client_credentials" -> "client ID rejected"
        "device_flow_disabled" -> "device flow is not enabled for this OAuth app"
        "unsupported_grant_type" -> "grant type rejected"
        "Not Found" -> "client ID not found"
        else -> "GitHub error \"${ReportLogText.safe(error).take(60)}\""
    }

    private fun parse(body: String): JSONObject? = try {
        JSONObject(body)
    } catch (_: JSONException) {
        null
    }
}
