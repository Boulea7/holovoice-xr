package dev.holovoice.xr

import dev.holovoice.xr.network.HoloVoiceDaemonClient
import dev.holovoice.xr.state.HoloVoiceController
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Contract A-T15 integration wiring: after the pure state-machine merge and
 * persistence, [HoloVoiceController.mergeSpeakers] must push the `speaker.merge`
 * frame through the daemon client (`sendSpeakerMerge`). The reducer semantics
 * (segments/partials/bookmarks/profiles reattribution, guards, persistence) are
 * covered by [SpeakerManagementTest]; this test locks the controller -> network
 * seam added when zones A and B were integrated.
 */
class SpeakerMergePropagationTest {

    private class RecordingMergeClient : HoloVoiceDaemonClient() {
        val mergeCalls = mutableListOf<Pair<String, String>>()

        override fun sendSpeakerMerge(sourceId: String, targetId: String): Boolean {
            mergeCalls.add(sourceId to targetId)
            return true
        }
    }

    @Test
    fun controllerMergeSpeakersPropagatesFrameToDaemonClient() {
        val client = RecordingMergeClient()
        val controller = HoloVoiceController(daemonClient = client)

        controller.mergeSpeakers("sp-source", "sp-target")

        assertEquals(listOf("sp-source" to "sp-target"), client.mergeCalls)
    }

    @Test
    fun everyMergeCallIsPropagatedInOrder() {
        val client = RecordingMergeClient()
        val controller = HoloVoiceController(daemonClient = client)

        controller.mergeSpeakers("sp-a", "sp-b")
        controller.mergeSpeakers("sp-b", "sp-c")

        assertEquals(
            listOf("sp-a" to "sp-b", "sp-b" to "sp-c"),
            client.mergeCalls,
        )
    }
}
