package app.manubrium.android.data

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

// Small readers for messages from the server, which may miss anything.

private val ID = Regex("[\\w-]{1,64}")
internal fun isId(text: String?): Boolean = text != null && ID.matches(text)

/** Live messages write some ids with dashes; everything else has them without. */
internal fun plainId(id: String): String = id.replace("-", "")

internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject
internal fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
internal fun JsonObject.long(name: String): Long? = text(name)?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() }
internal fun JsonObject.int(name: String): Int? = long(name)?.toInt()

/** A server time in milliseconds since 1970; without a zone it is UTC. */
internal fun isoMs(text: String?): Long? {
    if (text.isNullOrEmpty()) return null
    return runCatching { Instant.parse(text) }
        .recoverCatching { OffsetDateTime.parse(text).toInstant() }
        .recoverCatching { LocalDateTime.parse(text).toInstant(ZoneOffset.UTC) }
        .getOrNull()?.toEpochMilli()
}
