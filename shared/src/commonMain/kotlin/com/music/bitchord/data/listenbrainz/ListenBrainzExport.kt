package com.music.bitchord.data.listenbrainz

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One ListenBrainz export job from `/1/export/`. */
data class LbExportJob(
    val id: Int,
    val status: String,
    val progress: String?,
    val availableUntil: String?,
    val filename: String?,
    val startTime: Long?,
    val endTime: Long?,
)

/** Parsers for ListenBrainz's asynchronous history export API and archive. */
object ListenBrainzExport {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parseJob(body: String): LbExportJob? {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: return null
        return job(root)
    }

    fun parseJobs(body: String): List<LbExportJob> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull()
        val array = root as? JsonArray ?: return emptyList()
        return array.mapNotNull { it as? JsonObject }.mapNotNull(::job)
    }

    /** One line from an archive's `listens/<year>/<month>.jsonl`. */
    fun parseListenLine(line: String): LbListen? {
        val item = runCatching { json.parseToJsonElement(line) as? JsonObject }.getOrNull()
            ?: return null
        return ListenBrainzListens.parseListenObject(item)
    }

    private fun job(obj: JsonObject): LbExportJob? {
        val id = obj.long("export_id")?.toInt() ?: return null
        val status = obj.string("status") ?: return null
        return LbExportJob(
            id = id,
            status = status,
            progress = obj.string("progress"),
            availableUntil = obj.string("available_until"),
            filename = obj.string("filename"),
            startTime = obj.long("start_time"),
            endTime = obj.long("end_time"),
        )
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
}
