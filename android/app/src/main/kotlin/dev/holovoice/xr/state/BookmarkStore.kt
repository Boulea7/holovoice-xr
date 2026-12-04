package dev.holovoice.xr.state

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * T16 — a pinned quote (bookmark) on a caption turn. Bookmarks are part of the controller
 * UI state so the galgame frame, the backlog list and exports share one source of truth;
 * the records are persisted in app-private storage and survive process death.
 *
 * The record keeps the visible text at pin time so a later edit or transcript trim cannot
 * make the bookmark row blank; [segmentId] stays the link to the live segment when present.
 */
@Serializable
data class Bookmark(
    val segmentId: String,
    val utteranceId: String = "",
    val speakerId: String = "",
    val speakerName: String,
    val text: String,
    val translation: String? = null,
    val startMs: Long = 0L,
    val createdAtMs: Long = 0L,
)

/**
 * Thin versioned JSON store for [Bookmark] records. The codec/state transitions live in
 * [CaptionStateMachine] and are covered by JVM tests; this class only does atomic file I/O.
 */
class BookmarkStore(private val file: File) {

    constructor(context: Context) : this(File(context.applicationContext.filesDir, FILE_NAME))

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun load(): List<Bookmark> = runCatching {
        if (!file.isFile || !file.canRead()) return emptyList()
        json.decodeFromString<BookmarkVault>(file.readText(Charsets.UTF_8)).bookmarks
    }.getOrDefault(emptyList())

    fun save(bookmarks: List<Bookmark>): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(json.encodeToString(BookmarkVault(bookmarks = bookmarks)), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
            tmp.delete()
        }
        true
    }.getOrDefault(false)

    @Serializable
    private data class BookmarkVault(
        val schemaVersion: Int = SCHEMA_VERSION,
        val bookmarks: List<Bookmark> = emptyList(),
    )

    companion object {
        const val FILE_NAME = "holovoice_bookmarks_v1.json"
        const val SCHEMA_VERSION = 1
        const val MAX_BOOKMARKS = 200
    }
}
