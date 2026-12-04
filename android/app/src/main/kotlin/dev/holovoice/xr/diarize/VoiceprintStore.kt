package dev.holovoice.xr.diarize

import android.content.Context
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.model.SpeakerProfile
import dev.holovoice.xr.model.SpeakerRole
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Local persistent storage for enrolled 192-dim CAM++ wearer `"me"` voiceprint and remembered
 * renamed interlocutors inside app-private `filesDir` (100% offline, zero cloud dependency).
 */
class VoiceprintStore(
    private val storageFile: File,
) {
    constructor(context: Context) : this(File(context.filesDir, FILE_NAME))

    @Serializable
    private data class PersistedAnchor(
        val azimuthDeg: Float = 0f,
        val elevationDeg: Float = -6f,
        val distanceM: Float = 1.65f,
        val pinned: Boolean = false,
        val x: Float = 0f,
        val y: Float = -0.35f,
        val z: Float = -1.65f,
        val worldAnchorUuid: String? = null,
        val anchorSource: String = "seat",
    )

    @Serializable
    private data class PersistedSpeaker(
        val id: String,
        val name: String,
        val role: String,
        val colorHex: String,
        val enrolled: Boolean,
        val confidence: Float,
        val embedding: List<Float> = emptyList(),
        val anchor: PersistedAnchor = PersistedAnchor(),
    )

    @Serializable
    private data class PersistedVault(
        val schemaVersion: Int = 2,
        val speakers: List<PersistedSpeaker> = emptyList(),
    )

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
        encodeDefaults = true
    }

    fun loadSpeakers(): List<SpeakerProfile> {
        if (!storageFile.isFile || !storageFile.canRead()) {
            return listOf(SpeakerClusteringEngine.defaultSelfSpeaker())
        }
        val vault = runCatching {
            json.decodeFromString<PersistedVault>(storageFile.readText())
        }.getOrNull() ?: return listOf(SpeakerClusteringEngine.defaultSelfSpeaker())

        val loaded = vault.speakers.map { p ->
            SpeakerProfile(
                id = p.id,
                name = p.name,
                role = SpeakerRole.fromWire(p.role, isSelf = p.id == SpeakerClusteringEngine.SELF_SPEAKER_ID),
                colorHex = p.colorHex,
                enrolled = p.enrolled && p.embedding.isNotEmpty(),
                confidence = p.confidence,
                anchor = SpatialAnchor3D(
                    azimuthDeg = p.anchor.azimuthDeg,
                    elevationDeg = p.anchor.elevationDeg,
                    distanceM = p.anchor.distanceM,
                    pinned = p.anchor.pinned,
                    x = p.anchor.x,
                    y = p.anchor.y,
                    z = p.anchor.z,
                    worldAnchorUuid = p.anchor.worldAnchorUuid,
                    anchorSource = p.anchor.anchorSource,
                ),
                voiceprintVector = p.embedding,
            )
        }

        val hasSelf = loaded.any { it.isSelf }
        return if (hasSelf) loaded else listOf(SpeakerClusteringEngine.defaultSelfSpeaker()) + loaded
    }

    fun saveSpeakers(speakers: List<SpeakerProfile>): Boolean = runCatching {
        // T15: persist the full roster, including manually renamed / recolored / merged
        // interlocutors that have no CAM++ embedding yet (the previous enrollment-only filter
        // dropped those customizations on process restart).
        val toPersist = speakers.map { sp ->
            PersistedSpeaker(
                id = sp.id,
                name = sp.name,
                role = sp.role.wireId,
                colorHex = sp.colorHex,
                enrolled = sp.enrolled,
                confidence = sp.confidence,
                embedding = sp.voiceprintVector,
                anchor = PersistedAnchor(
                    azimuthDeg = sp.anchor.azimuthDeg,
                    elevationDeg = sp.anchor.elevationDeg,
                    distanceM = sp.anchor.distanceM,
                    pinned = sp.anchor.pinned,
                    x = sp.anchor.x,
                    y = sp.anchor.y,
                    z = sp.anchor.z,
                    worldAnchorUuid = sp.anchor.worldAnchorUuid,
                    anchorSource = sp.anchor.anchorSource,
                ),
            )
        }
        storageFile.parentFile?.mkdirs()
        val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
        tmp.writeText(json.encodeToString(PersistedVault(speakers = toPersist)))
        if (!tmp.renameTo(storageFile)) {
            storageFile.writeText(tmp.readText())
            tmp.delete()
        }
        true
    }.getOrDefault(false)

    fun clearSelfVoiceprint(): Boolean {
        val current = loadSpeakers().map { sp ->
            if (sp.isSelf) sp.copy(enrolled = false, voiceprintVector = emptyList()) else sp
        }
        return saveSpeakers(current)
    }

    companion object {
        const val FILE_NAME = "holovoice_voiceprints.json"
    }
}
