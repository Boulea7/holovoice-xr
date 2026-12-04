package dev.holovoice.xr.models

import java.util.Base64

/**
 * Embedded, self-contained bzip2/tar fixtures for the T23 extractor/runner tests.
 * They are tiny synthetic archives (not model binaries) encoded as base64 so the CI
 * "no committed *.tar.bz2" binary hygiene check stays green.
 */
object ModelTestFixtures {
    const val SMALL_TAR_BZ2_B64 = "QlpoOTFBWSZTWbM5jsgAAbX/////////////////////////////////////////////wALbhIAASYACYAAmAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACTAATAAEwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAGlCm1E8kMTE0aaDEDRoA0yYmmmjCaeppppkMEBpoMJiNDTJpoyMg0Mhk00aZAyGJkYJowjJpo0wJpiYIyBhAaGE0AVVEUw1NCZgptpGUyZGQ9RhpBiaZNoTTIMmQ0Bho0TNQGRtNTTEYARgTExGAjIBhGQBoaaaYJoMg00aZMTE0xNqNGD97wPeYzJLaAGkYvJppEQOSgQBD/EYuheXXsBfJEmgBQQkYEJGECmhglSKJYhkSXIiYIYEyRjnTq5okJgjlRmyrFXJwnTnisFZOfK0Vs6A6ErhXTojozpCeOlJeCgQ14r5YCwk+WI6c6g6k6osZZCyl0t9vueCL8YCgLJbKOko7aQ38m4J8t3WxIEAOxQBpAgkGAEEbXhG48gAmaQA0mRDgCAXzETCxHoCDIYEBDBkezEeQZj0KUDjkkgYERJBA4GpJBGeQUiCMBA0AKAFNargTS4lgO0LkUPalW7YiVLty71gvCnTxJ1o7k7oid2d4SXeldI11LCXYu5Q0JIypOUVFYyYgTEYjktRE3JkYvZfDvi+l+KMjnflIWmvlK8InusIhQQ+GYK1lrI1BPxbYThfzAHicS+7rAnYSRSFUKWXlqUmZUkCqKrIvHItPjKfM1FFJckybJojShgySiEcjsHTrkRUUiFQhVepE6QlVKnKE6SiQljyCoGEMKYY8k8ow5iDEmKMWYwxpjjHmQPLPMMiZIyZlDKmWPNMuZgzJ5xmjNmcPPPQM6Z4z5oDQmiNGeiekaQ0p6Z6h6p6x657B7JpjTmoNSe0e2ao1Z7h7p7x758B8J8R8ZrD5D5T5jWnzmuPoNefSbA2JsjZm0PqNqfWfYfafcbY2595+B+J+RuD8zcn6H6mH3RhT9jdm8P3N6b435/BwDgnCP5OGf0VPiGSOKcY/s45IqYh0hxz/D/TkH/H/klBAg5JyTlHLOYc0XckU4UJCzOY7I"
    const val LAYOUT_TAR_BZ2_B64 = "QlpoOTFBWSZTWQl1Ge4ABiv/g++QACVCA//lIAEEAP//33BAAAADihhAAlKo5oUEUoFBtqRtRoaGg9JoYj1AAA9QSRIyZUaekMgGRkHog0aNNNAA5gEwAmAAEwABMAARUp5Se0QaaT1G0TQAANDQAA16tD/0HdjAI05ipQEMo9qtaAkDzEkIxxxYnxQqxvHUI3LBG6CJSmVTd2bCIcRMSQMCIiIRIRzEVCYC0tWSSTw7l9LvPGZEyFyDImSRRECJUiQ5UjSjkcg17atZyhALWbpEbomjc0TRE4g0GMSYEHNzWUZ+Ts7evPUIkoZJMhs6GZGRgwIuL5XvXpwsjoaDRmlZUxJmYQzGHPH7okXVknhWIhaURSFHNjonYThCLoiibTa+Ig9covBZuoRRFYfhcUXWXGXJl7N+QjWbEoujmHURqSwTOmss12UxqvKA+pIEH3SN6E7yaowMSgM6bAEbrU2K2zCSKSJJLQQcEUUTCgyXEbdKgOHDvGA+EpTFslNxwLWySpPlZwqW0gQMCQUBoX0b6fDEnjgIDXw4yk26C1uPg3YqA5S5KEnk01wUBy3zeTDUJOEoAg7iSQRkLEkkCImUXBcQpFBzGA3kQdJGVY7KwzJNbTOYktJk0yCX0yC1pYwliToT6yWE0Lrl/zf+/0cWW/ntsSQlaRoUBo8jQlYlokvzgKUklDpMSfxnTO4j+ErpqL04ggxMYwSAFBuMUNiCcaq/4u5IpwoSAS6jPcA="
    const val EVIL_TAR_BZ2_B64 = "QlpoOTFBWSZTWQOZOOsAAFx9gMmAAAJAA/eAAEBmZV/ACAggAHUQp6gNpNBpiNGRmoJKQaDQMgAAfcuIkIMZEIRDh85B1EyBDAYbd2PjZc0TWAhAhAnPZB2F1pB69vc94xKcqIRqOqMXzSpqRbREQPxdyRThQkAOZOOs"
    const val PLAIN_BZ2_B64 = "QlpoOTFBWSZTWYnZkjAAAh/fgAAQQAB/4ABAAQAfJNZQMADYBRoaAAAAo0NAAAAFVUPCTNNID00T1KAegEwOoEQJAbgZASA7gZgaAUA1AqBUDcDUCwGwEAIAXA+gWAQAiBgC4HYDgCYFwLgUA/AYAwBADAH8XckU4UJCJ2ZIwA=="

    val SMALL_TAR_BZ2: ByteArray get() = decode(SMALL_TAR_BZ2_B64)
    val LAYOUT_TAR_BZ2: ByteArray get() = decode(LAYOUT_TAR_BZ2_B64)
    val EVIL_TAR_BZ2: ByteArray get() = decode(EVIL_TAR_BZ2_B64)
    val PLAIN_BZ2: ByteArray get() = decode(PLAIN_BZ2_B64)

    /** Content of the repetitive plain-bz2 payload generated alongside [PLAIN_BZ2]. */
    val PLAIN_PAYLOAD: ByteArray =
        ("HoloVoice bzip2 decode fixture 0123456789\n").repeat(64).toByteArray()

    fun decode(base64: String): ByteArray = Base64.getDecoder().decode(base64)
}
