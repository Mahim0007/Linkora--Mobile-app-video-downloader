package app.linkora

import app.linkora.update.Updater
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Version comparison behind the in-app update popup. Updater.isNewer is
 * private, so it is invoked reflectively; if it is ever made internal/
 * public, replace this with a direct call.
 */
class UpdaterVersionTest {

    private fun isNewer(remote: String, current: String): Boolean {
        val method = Updater::class.java.getDeclaredMethod(
            "isNewer", String::class.java, String::class.java
        )
        method.isAccessible = true
        return method.invoke(Updater, remote, current) as Boolean
    }

    @Test
    fun newerVersionsDetected() {
        assertTrue(isNewer("1.0.1", "1.0.0"))
        assertTrue(isNewer("1.1.0", "1.0.9"))
        assertTrue(isNewer("2.0.0", "1.9.9"))
        assertTrue(isNewer("1.0.10", "1.0.9")) // numeric, not lexicographic
        assertTrue(isNewer("1.1", "1.0.9"))
    }

    @Test
    fun sameOrOlderNotOffered() {
        assertFalse(isNewer("1.0.0", "1.0.0"))
        assertFalse(isNewer("1.0.0", "1.0.1"))
        assertFalse(isNewer("0.9.9", "1.0.0"))
        assertFalse(isNewer("1.0", "1.0.0"))
    }
}
