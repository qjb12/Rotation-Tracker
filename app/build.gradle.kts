plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Private values come from .env in the project root (see .env.example), or from environment
// variables of the same names, which win. The app gets them through BuildConfig, and the
// sensors through a secrets.h generated next to each sketch, so the two always match.
val secretKeys = listOf("HOTSPOT_SSID", "HOTSPOT_PASS", "SENSOR_AP_PASS")

val dotEnv: Map<String, String> =
    providers.fileContents(rootProject.layout.projectDirectory.file(".env")).asText.orNull.orEmpty()
        .removePrefix("﻿")
        .lines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && '=' in it }
        .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }

val secrets: Map<String, String> = secretKeys.associateWith { key ->
    providers.environmentVariable(key).orNull ?: dotEnv[key].orEmpty()
}
val missingSecrets = secrets.filterValues { it.isEmpty() }.keys

/** [value] as a string literal, for Java and C alike. */
fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// Without them the app still builds (tests and the Preview player need no sensors), but
// it can't join any.
if (missingSecrets.isNotEmpty()) {
    logger.warn("Not set: ${missingSecrets.joinToString()}. Copy .env.example to .env and fill it in, or the app can't connect to the sensors.")
}

val generateFirmwareSecrets by tasks.registering {
    description = "Writes secrets.h next to each sensor sketch, from .env."
    val header = buildString {
        appendLine("// Generated from .env by the app's Gradle build. Don't edit or commit.")
        appendLine("#pragma once")
        secrets.forEach { (key, value) -> appendLine("#define SECRET_$key ${quoted(value)}") }
    }
    val complete = missingSecrets.isEmpty()
    val targets = listOf("HipSensor", "ClubSensor").map { rootProject.file("firmware/$it/secrets.h") }
    inputs.property("header", header)
    outputs.files(targets)
    onlyIf { complete }
    doLast { targets.forEach { it.writeText(header) } }
}
tasks.named("preBuild") { dependsOn(generateFirmwareSecrets) }

android {
    namespace = "com.example.rotationtracker"
    compileSdk = 34

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "com.example.rotationtracker"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        secrets.forEach { (key, value) -> buildConfigField("String", key, quoted(value)) }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    kotlinOptions {
        jvmTarget = "1.8"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    testImplementation("junit:junit:4.13.2")
}