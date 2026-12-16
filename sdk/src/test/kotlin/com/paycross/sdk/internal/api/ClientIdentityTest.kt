package com.paycross.sdk.internal.api

import com.paycross.sdk.BuildConfig
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ClientIdentityTest {
    private val platform = "PayCross-Android/" + BuildConfig.SDK_VERSION
    private val headerSafe = Regex("[A-Za-z0-9._+/ -]+")

    @Before
    fun setup() {
        ClientIdentity.reset()
    }

    @After
    fun tearDown() {
        ClientIdentity.reset()
    }

    private val validPairs = listOf(
        "Flutter" to "0.9.0",
        "A" to "0",
        "A" + "b".repeat(23) to "1" + "a".repeat(31),
        "Flutter" to "0.9.0-rc.1+build.5"
    )

    private val invalidPairs = listOf(
        "" to "1",
        "1Flutter" to "1",
        "A" + "b".repeat(24) to "1",
        "Flu tter" to "1",
        "Flutter\n" to "1",
        "Flutter/x" to "1",
        "Flütter" to "1",
        "Flutter-x" to "1",
        "Flutter" to "",
        "Flutter" to "-1",
        "Flutter" to "1" + "a".repeat(32),
        "Flutter" to "1 0",
        "Flutter" to "1.0\n",
        "Flutter" to "1.0\r\nX-Evil: 1",
        "Flutter" to "1.0_a"
    )

    @Test
    fun `register accepts only the grammar and ignores the rest without throwing`() {
        for (start in listOf(null, "Base" to "1")) {
            val before = start?.let { "PayCross-${it.first}/${it.second} $platform" } ?: platform

            for ((name, version) in validPairs) {
                ClientIdentity.reset()
                start?.let { ClientIdentity.register(it.first, it.second) }
                ClientIdentity.register(name, version)
                val agent = ClientIdentity.userAgent()
                assertEquals("PayCross-$name/$version $platform", agent)
                assertTrue(headerSafe.matches(agent))
            }

            for ((name, version) in invalidPairs) {
                ClientIdentity.reset()
                start?.let { ClientIdentity.register(it.first, it.second) }
                ClientIdentity.register(name, version)
                val agent = ClientIdentity.userAgent()
                assertEquals(before, agent)
                assertFalse(agent.contains('\r') || agent.contains('\n'))
                assertTrue(headerSafe.matches(agent))
            }
        }
    }

    @Test
    fun `SDK_VERSION is the gradle version and the platform token uses it`() {
        val property = requireNotNull(System.getProperty("paycross.version"))
        assertFalse(property.isBlank())
        assertEquals(property, BuildConfig.SDK_VERSION)
        assertTrue(Regex("[0-9A-Za-z][0-9A-Za-z.+-]{0,31}").matches(BuildConfig.SDK_VERSION))

        ClientIdentity.reset()

        assertEquals("PayCross-Android/$property", ClientIdentity.userAgent())
    }

    @Test
    fun `concurrent registrations never show a mix of two registrations`() {
        val stop = AtomicBoolean(false)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        val writers = listOf("Alpha" to "1", "Beta" to "2").map { (name, version) ->
            Thread {
                while (!stop.get() && System.nanoTime() < deadline) {
                    ClientIdentity.register(name, version)
                }
            }
        }
        writers.forEach { it.start() }

        val seen = HashSet<String>()
        repeat(50_000) { seen.add(ClientIdentity.userAgent()) }

        stop.set(true)
        writers.forEach { it.join(20_000) }
        writers.forEach { assertFalse(it.isAlive) }

        val allowed = setOf(
            platform,
            "PayCross-Alpha/1 $platform",
            "PayCross-Beta/2 $platform"
        )
        assertTrue("unexpected values: $seen", allowed.containsAll(seen))
    }
}
