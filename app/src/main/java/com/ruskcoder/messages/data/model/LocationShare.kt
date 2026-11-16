package com.ruskcoder.messages.data.model

import android.util.Base64
import android.util.Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLDecoder
import java.util.zip.Inflater

private const val FIND_MY_BUNDLE_MARKER = "com.apple.findmy"
private const val PAYLOAD_KEY = "FindMyMessagePayloadZippedDataKey="

/** Whether a balloon came from Find My's iMessage extension rather than from a game. */
fun isFindMyBundle(bundleId: String?): Boolean =
    bundleId?.contains(FIND_MY_BUNDLE_MARKER, ignoreCase = true) == true

/**
 * The JSON inside a Find My balloon, the way OpenBubbles' `find_my.dart` reads it: base64 of raw
 * deflate, in one query parameter of the balloon's url.
 */
fun decodeFindMyPayload(url: String?): JsonObject? = runCatching {
    val encoded = url.orEmpty().substringAfter(PAYLOAD_KEY, "").substringBefore('&')
    // A literal + in this url is base64, not a space.
    val base64 = URLDecoder.decode(encoded.replace("+", "%2B"), "UTF-8")
    val inflater = Inflater(true)
    inflater.setInput(Base64.decode(base64, Base64.DEFAULT))
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (!inflater.finished()) {
        val read = inflater.inflate(buffer)
        if (read == 0) break
        output.write(buffer, 0, read)
    }
    inflater.end()
    Json.parseToJsonElement(output.toString("UTF-8")).jsonObject
}.onFailure {
    // The url's parameter names and the failure, never its values: those say where someone is.
    val parameters = url.orEmpty().substringAfter('?', "").split('&').map { it.substringBefore('=') }
    Log.w("LocationShare", "could not read a Find My balloon: ${it.javaClass.simpleName}, parameters=$parameters")
}.getOrNull()

/** The bubble for a Find My balloon. Holds up with nothing decoded: it just has no map then. */
fun findMyShare(url: String?, bundleId: String?, senderHandle: String?): Attachment.LocationShare {
    val payload = decodeFindMyPayload(url)
    val initial = payload?.get("initialLocation") as? JsonObject
    val kind = payload?.get("kind") as? JsonObject
    if (payload != null && initial == null) Log.w("LocationShare", "no initial location; fields=${payload.keys}")
    return Attachment.LocationShare(
        url = url,
        bundleId = bundleId,
        senderHandle = senderHandle,
        latitude = initial?.get("latitude")?.jsonPrimitive?.doubleOrNull,
        longitude = initial?.get("longitude")?.jsonPrimitive?.doubleOrNull,
        isRequest = kind?.containsKey("request") == true,
    )
}

/**
 * Rows stored before Find My balloons had a type of their own were filed as games. Read here rather
 * than rewritten, so those old bubbles come right without a migration.
 */
fun Attachment.upgradingFindMy(senderHandle: String?): Attachment =
    if (this is Attachment.GameInvite && isFindMyBundle(bundleId)) findMyShare(url, bundleId, senderHandle) else this
