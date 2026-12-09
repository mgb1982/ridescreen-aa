// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The unit tests run on the desktop JVM, whose regular expressions are another engine than Android's (ICU). What only
 * the JVM accepts passes every test and then throws on the phone: build 623 did not open because a pattern used the
 * Unicode character class flag in a class loaded at start-up. This test reads the sources for those constructs.
 */
class AndroidRegexGuardTest {
    private val banned = listOf(
        "UNICODE_CHARACTER_CLASS",   // Pattern flag: IllegalArgumentException on Android
        "(?U)",                      // the same flag, inline
        "\\p{Is",                  // \p{IsAlphabetic} and friends: JVM only
        "\\p{java",                // \p{javaLowerCase} and friends: JVM only
    )

    @Test fun noJvmOnlyRegexInTheApp() {
        val root = sequenceOf(File("src/main/java"), File("app/src/main/java")).firstOrNull { it.isDirectory }
        assertTrue("sources not found from ${File(".").absolutePath}", root != null)
        val hits = ArrayList<String>()
        root!!.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            f.readLines().forEachIndexed { i, line ->
                val code = line.substringBefore("//")
                for (b in banned) if (code.contains(b)) hits.add("${f.name}:${i + 1} $b")
            }
        }
        assertTrue("JVM-only regular expression constructs: $hits", hits.isEmpty())
    }
}
