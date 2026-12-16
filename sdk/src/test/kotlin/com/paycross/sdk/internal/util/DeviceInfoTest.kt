package com.paycross.sdk.internal.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceInfoTest {

    @Test
    fun `a tablet starts at 600 dp of smallest width`() {
        val cases = listOf(
            Pair(320, "phone"),
            Pair(411, "phone"),
            Pair(599, "phone"),
            Pair(600, "tablet"),
            Pair(720, "tablet"),
            Pair(1280, "tablet")
        )
        for ((width, expected) in cases) {
            assertEquals("width $width", expected, DeviceInfo.type(width))
        }
    }

    @Test
    fun `an undefined smallest width sends no device type`() {
        for (width in listOf(0, -1, Int.MAX_VALUE)) {
            assertNull("width $width", DeviceInfo.type(width))
        }
    }

    @Test
    fun `os is Android plus the release`() {
        val cases = listOf(
            Pair("14", "Android 14"),
            Pair("8.1.0", "Android 8.1.0"),
            Pair(" 13 ", "Android 13")
        )
        for ((release, expected) in cases) {
            assertEquals("release '$release'", expected, DeviceInfo.os(release))
        }
    }

    @Test
    fun `a blank or unknown value is left out`() {
        val cases = listOf(
            Pair("os(null)", DeviceInfo.os(null)),
            Pair("os(\"\")", DeviceInfo.os("")),
            Pair("os(\"   \")", DeviceInfo.os("   ")),
            Pair("os(\"\\n\")", DeviceInfo.os("\n")),
            Pair("os(\"unknown\")", DeviceInfo.os("unknown")),
            Pair("os(\"UNKNOWN\")", DeviceInfo.os("UNKNOWN")),
            Pair("model(\"Google\", \"\")", DeviceInfo.model("Google", "")),
            Pair("model(\"Google\", \"unknown\")", DeviceInfo.model("Google", "unknown")),
            Pair("model(\"Google\", \"Unknown\")", DeviceInfo.model("Google", "Unknown")),
            Pair("model(\"Google\", null)", DeviceInfo.model("Google", null)),
            Pair("model(null, null)", DeviceInfo.model(null, null))
        )
        for ((label, actual) in cases) {
            assertNull(label, actual)
        }
    }

    @Test
    fun `model is manufacturer and model, or the model alone`() {
        val cases = listOf(
            Triple("Google", "Pixel 8", "Google Pixel 8"),
            Triple("samsung", "SM-S918B", "samsung SM-S918B"),
            Triple(null, "Pixel 8", "Pixel 8"),
            Triple("unknown", "Android SDK built for x86", "Android SDK built for x86"),
            Triple("", "Pixel 8", "Pixel 8"),
            Triple(" Google ", "  Pixel 8 ", "Google Pixel 8")
        )
        for ((manufacturer, model, expected) in cases) {
            assertEquals("model($manufacturer, $model)", expected, DeviceInfo.model(manufacturer, model))
        }
    }

    @Test
    fun `control characters become spaces`() {
        val cases = listOf(
            Triple("os(\"1\\t4\")", "Android 1 4", DeviceInfo.os("1\t4")),
            Triple("os(\"14\\n\")", "Android 14", DeviceInfo.os("14\n")),
            Triple("model(\"Google\", \"Pixel\\t8\")", "Google Pixel 8", DeviceInfo.model("Google", "Pixel\t8")),
            Triple("model(\"\\u0000Google\", \"Pixel 8\")", "Google Pixel 8", DeviceInfo.model("\u0000Google", "Pixel 8"))
        )
        for ((label, expected, actual) in cases) {
            assertEquals(label, expected, actual)
        }
    }

    @Test
    fun `a value is cut at 64 characters`() {
        val cases = listOf(
            Triple("model 64 a", "a".repeat(64), DeviceInfo.model(null, "a".repeat(64))),
            Triple("model 65 a", "a".repeat(64), DeviceInfo.model(null, "a".repeat(65))),
            Triple(
                "model 40 m and 40 n",
                "m".repeat(40) + " " + "n".repeat(23),
                DeviceInfo.model("m".repeat(40), "n".repeat(40))
            ),
            Triple("os 100 x", "Android " + "x".repeat(56), DeviceInfo.os("x".repeat(100)))
        )
        for ((label, expected, actual) in cases) {
            assertEquals(label, expected, actual)
            assertEquals("$label length", 64, actual?.length)
        }
    }

    @Test
    fun `a cut never splits a surrogate pair or leaves a trailing space`() {
        val cases = listOf(
            Pair("a x 63 and an emoji", DeviceInfo.model(null, "a".repeat(63) + "😀")),
            Pair("a x 63 and a space and b", DeviceInfo.model(null, "a".repeat(63) + " b"))
        )
        val expected = "a".repeat(63)
        for ((label, actual) in cases) {
            assertEquals(label, expected, actual)
        }
    }
}
