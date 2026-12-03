package dev.holovoice.xr.audio

/** The phone receiver never acquires the headset recorder. A live headset caption session can share it. */
internal class HeadsetMicrophone {
    class Capture(val enrollmentOnly: Boolean)

    @Volatile
    var active: Capture? = null
        private set

    @Synchronized
    fun acquire(enrollmentOnly: Boolean): Capture? {
        if (enrollmentOnly && active != null) return null
        return Capture(enrollmentOnly).also { active = it }
    }

    @Synchronized
    fun release(enrollmentOnly: Boolean): Boolean {
        val capture = active ?: return false
        if (enrollmentOnly && !capture.enrollmentOnly) return false
        active = null
        return true
    }
}
