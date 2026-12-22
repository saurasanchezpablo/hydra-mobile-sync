package gg.hydralauncher.mobile.core.network.debrid

import gg.hydralauncher.mobile.core.network.HydraJson
import gg.hydralauncher.mobile.core.network.model.AllDebridErrorDto
import gg.hydralauncher.mobile.core.network.model.AllDebridReplyDto
import gg.hydralauncher.mobile.core.network.model.PremiumizeReplyDto
import gg.hydralauncher.mobile.core.network.model.RealDebridErrorDto
import gg.hydralauncher.mobile.core.network.model.TorBoxReplyDto
import java.io.IOException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import retrofit2.HttpException

/** A debrid service said no. The message is its own code for why, which holds nothing of the user's. */
class DebridException(val reason: Reason, code: String) : Exception(code) {
    enum class Reason {
        /** It doesn't take the token. */
        Token,

        /** The account has no paid plan. */
        Premium,

        /** What was asked for isn't there anymore. */
        Gone,

        /** Anything else: a limit, a hoster it can't reach, a file it won't serve. */
        Refused,
    }
}

/** Calls Real-Debrid. Throws an [IOException] when asking again later may help. */
suspend fun <T> realDebrid(call: suspend () -> T): T = answered(call) { error ->
    val code = error.body(RealDebridErrorDto.serializer())?.code ?: return@answered null
    val reason = when (code) {
        // bad token, account locked, account not activated
        8, 14, 15 -> DebridException.Reason.Token
        // permission denied, hoster not free
        9, 20 -> DebridException.Reason.Premium
        // unknown, unavailable, taken down
        7, 24, 35 -> DebridException.Reason.Gone
        // slow down
        5, 34 -> return@answered null
        else -> DebridException.Reason.Refused
    }
    DebridException(reason, "Real-Debrid $code")
}

/** Calls AllDebrid for the data in its answer. */
suspend fun allDebrid(call: suspend () -> AllDebridReplyDto): JsonElement {
    val reply = answered(call) { it.body(AllDebridReplyDto.serializer())?.error?.toException() }
    if (reply.status != "success") throw (reply.error ?: AllDebridErrorDto()).toException()
    return reply.data ?: throw AllDebridErrorDto().toException()
}

/** It can come with one magnet, too, in an answer that's otherwise fine. */
fun AllDebridErrorDto.toException(): DebridException {
    val reason = when {
        code.startsWith("AUTH_") -> DebridException.Reason.Token
        "PREMIUM" in code || "FREE_TRIAL" in code -> DebridException.Reason.Premium
        code == "LINK_DOWN" || code == "MAGNET_INVALID_ID" -> DebridException.Reason.Gone
        else -> DebridException.Reason.Refused
    }
    return DebridException(reason, "AllDebrid $code")
}

suspend fun premiumize(call: suspend () -> PremiumizeReplyDto): PremiumizeReplyDto {
    val reply = answered(call) { it.body(PremiumizeReplyDto.serializer())?.toException() }
    return if (reply.status == "success") reply else throw reply.toException()
}

/** Premiumize mostly explains itself in words. */
private fun PremiumizeReplyDto.toException(): DebridException {
    val text = message.orEmpty().lowercase()
    val reason = when {
        code == "authentication_failed" || "not logged in" in text -> DebridException.Reason.Token
        "premium" in text && "account" in text -> DebridException.Reason.Premium
        else -> DebridException.Reason.Refused
    }
    return DebridException(reason, "Premiumize ${code ?: "error"}")
}

/** Calls TorBox for the data in its answer; null when it has none. */
suspend fun torBox(call: suspend () -> TorBoxReplyDto): JsonElement? {
    val reply = answered(call) { it.body(TorBoxReplyDto.serializer())?.toException() }
    return if (reply.success) reply.data else throw reply.toException()
}

private fun TorBoxReplyDto.toException(): DebridException {
    val reason = when (error) {
        "BAD_TOKEN", "NO_AUTH", "AUTH_ERROR" -> DebridException.Reason.Token
        "PLAN_RESTRICTED_FEATURE" -> DebridException.Reason.Premium
        "ITEM_NOT_FOUND" -> DebridException.Reason.Gone
        else -> DebridException.Reason.Refused
    }
    return DebridException(reason, "TorBox ${error ?: "error"}")
}

/** Runs [call]; [refusal] reads why the service said no, or gives null when that isn't what it said. */
private suspend fun <T> answered(call: suspend () -> T, refusal: (HttpException) -> DebridException?): T = try {
    call()
} catch (error: HttpException) {
    val status = error.code()
    throw when {
        status == 429 -> IOException("Too many requests")
        else -> refusal(error) ?: when {
            status >= 500 || status == 408 -> IOException("The service answered $status")
            status == 401 -> DebridException(DebridException.Reason.Token, "$status")
            else -> DebridException(DebridException.Reason.Refused, "$status")
        }
    }
} catch (error: SerializationException) {
    // its message quotes the answer
    throw IOException("The service answered something else than usual")
}

private fun <T> HttpException.body(serializer: KSerializer<T>): T? = try {
    response()?.errorBody()?.string()?.let { HydraJson.decodeFromString(serializer, it) }
} catch (_: SerializationException) {
    null
}
