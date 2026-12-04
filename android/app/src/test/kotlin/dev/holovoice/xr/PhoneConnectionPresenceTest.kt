package dev.holovoice.xr

import dev.holovoice.xr.network.PhoneConnectionPresence
import java.net.Socket
import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneConnectionPresenceTest {
    @Test fun replacedSocketCanCloseWithoutDisconnectingThePhone() {
        val events = mutableListOf<String>()
        val presence = PhoneConnectionPresence({ events.add("connected $it") }, { events.add("disconnected") })
        Socket().use { first ->
            Socket().use { replacement ->
                presence.join(first, "phone")
                presence.join(replacement, "phone")
                presence.leave(first)
                presence.leave(first)
                assertEquals(listOf("connected phone"), events)
                presence.leave(replacement)
                assertEquals(listOf("connected phone", "disconnected"), events)
            }
        }
    }

    @Test fun failedHandshakeAndDuplicateCloseCannotOverwriteTheNextConnection() {
        val events = mutableListOf<String>()
        val presence = PhoneConnectionPresence({ events.add(it) }, { events.add("gone") })
        Socket().use { first ->
            Socket().use { other ->
                presence.leave(other)
                presence.join(first, "one")
                presence.join(first, "one")
                presence.leave(first)
                presence.join(other, "two")
                presence.leave(first)
                assertEquals(listOf("one", "gone", "two"), events)
            }
        }
    }
}
