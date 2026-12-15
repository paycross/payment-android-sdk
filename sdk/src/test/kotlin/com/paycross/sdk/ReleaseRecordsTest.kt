package com.paycross.sdk

import com.google.gson.annotations.SerializedName
import com.paycross.sdk.internal.api.models.BrowserInfo
import com.paycross.sdk.internal.api.models.CardData
import com.paycross.sdk.internal.api.models.SubmitCardRequest
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

class ReleaseRecordsTest {

    @Test fun `the records agree on one version`() {
        val root = repoRoot()
        val gradle = File(root, "gradle.properties").readText()
        val readme = File(root, "README.md").readText()
        val changelog = File(root, "CHANGELOG.md").readText()
        val gradleVersion = onlyMatch(gradle, """(?m)^paycrossVersion=(.+)$""", "gradle.properties paycrossVersion")
        val versions = linkedMapOf(
            "gradle.properties paycrossVersion" to gradleVersion,
            "README Kotlin snippet" to onlyMatch(readme, """implementation\("com\.pay-cross:paycross-android:([^"]+)"\)""", "README Kotlin snippet"),
            "README Groovy snippet" to onlyMatch(readme, """implementation 'com\.pay-cross:paycross-android:([^']+)'""", "README Groovy snippet"),
            "CHANGELOG first heading" to requireNotNull(Regex("""(?m)^## \[(\d+\.\d+\.\d+)\] - """).find(changelog)) { "CHANGELOG has no version heading" }.groupValues[1],
        )
        val listing = versions.entries.joinToString(", ") { "${it.key} is ${it.value}" }
        versions.forEach { (source, version) ->
            assertEquals("$source disagrees with gradle.properties; all four: $listing", gradleVersion, version)
        }
    }

    @Test fun `data safety names exactly the fields the SDK sends`() {
        val section = section(File(repoRoot(), "README.md").readText(), "## Data safety")
        val names = wireNames(SubmitCardRequest::class.java, CardData::class.java, BrowserInfo::class.java)
        assertTrue("no wire names were found by reflection", names.isNotEmpty())
        assertTrue("device_model was not found by reflection", "device_model" in names)
        assertTrue("saved_uuid was not found by reflection", "saved_uuid" in names)
        val missing = names.filterNot { "`$it`" in section }.sorted()
        assertTrue("Data safety does not name: ${missing.joinToString(", ")}", missing.isEmpty())
        val extra = unsentNames(section, names)
        assertTrue("Data safety names fields the SDK does not send: ${extra.joinToString(", ")}", extra.isEmpty())
    }

    @Test fun `data safety flags a named field the SDK does not send`() {
        val fixture = "| Old | `session`, `legacy_token` | Every payment | Financial info |"
        assertEquals(listOf("legacy_token"), unsentNames(fixture, setOf("session")))
    }

    @Test fun `accessibility claims a design goal, not a certification`() {
        val section = section(File(repoRoot(), "README.md").readText(), "## Accessibility")
        assertTrue("the Accessibility section is empty", section.isNotBlank())
        assertTrue("Accessibility must say the sheet is designed to meet WCAG 2.1 level AA", section.contains("designed to meet"))
        val lower = section.lowercase()
        listOf("certified", "compliant", "conforms").forEach { word ->
            assertFalse("Accessibility must not say \"$word\"", lower.contains(word))
        }
    }

    private fun repoRoot(): File {
        val start = File(System.getProperty("user.dir")).absoluteFile
        var dir: File? = start
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            dir = dir.parentFile
        }
        throw AssertionError("no settings.gradle.kts above ${System.getProperty("user.dir")}")
    }

    private fun onlyMatch(text: String, pattern: String, source: String): String {
        val matches = Regex(pattern, RegexOption.MULTILINE).findAll(text).toList()
        assertEquals("$source must name one version, found ${matches.size}", 1, matches.size)
        return matches.single().groupValues[1].trim()
    }

    private fun section(markdown: String, heading: String): String {
        val lines = markdown.lines()
        val start = lines.indexOfFirst { it.trimEnd() == heading }
        assertTrue("README has no $heading section", start >= 0)
        val rest = lines.drop(start + 1)
        val end = rest.indexOfFirst { it.startsWith("## ") }
        return (if (end < 0) rest else rest.take(end)).joinToString("\n")
    }

    private fun unsentNames(section: String, names: Set<String>): List<String> {
        val named = Regex("`([a-z][a-z0-9_]*)`").findAll(section).map { it.groupValues[1] }.toSet()
        return (named - names).sorted()
    }

    private fun wireNames(vararg types: Class<*>): Set<String> =
        types.flatMap { type ->
            type.declaredFields
                .filterNot { Modifier.isStatic(it.modifiers) || it.isSynthetic }
                .map { field -> field.getAnnotation(SerializedName::class.java)?.value ?: field.name }
        }.toSet()
}
