import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.paycross.demo"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.paycross.demo"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    implementation(project(":sdk"))

    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("com.squareup.okhttp3:okhttp:4.12.1")
    implementation("com.google.zxing:core:3.5.4")
    implementation("com.google.code.gson:gson:2.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}

tasks.register("checkConsumerRules") {
    val mapping = layout.buildDirectory.file("intermediates/mapping/release/minifyReleaseWithR8/mapping.txt")
    val kept = listOf(
        "com.paycross.sdk.PayCrossResult\$Success", "com.paycross.sdk.PayCrossResult\$Failure",
        "com.paycross.sdk.PayCrossResult\$Pending", "com.paycross.sdk.PayCrossResult\$Cancelled",
        "com.paycross.sdk.Recovery", "com.paycross.sdk.PendingReason",
        "com.paycross.sdk.internal.api.models.StatusResponse", "com.paycross.sdk.internal.api.models.SessionResponse",
        "com.paycross.sdk.internal.api.models.SubmitCardRequest", "com.paycross.sdk.internal.api.models.SubmitCardResponse"
    )
    dependsOn("minifyReleaseWithR8")
    doLast {
        val lines = mapping.get().asFile.readLines()
        val problems = mutableListOf<String>()
        for (cls in kept) {
            val start = lines.indexOf("$cls -> $cls:")
            if (start < 0) { problems += "$cls was renamed or removed"; continue }
            lines.drop(start + 1).takeWhile { it.startsWith(" ") }.filter { " -> " in it && "(" !in it }.forEach {
                val (decl, newName) = it.trim().split(" -> ")
                if (decl.substringAfterLast(' ') != newName) problems += "$cls field $decl became $newName"
            }
        }
        check(problems.isEmpty()) { problems.joinToString("\n") }
    }
}
