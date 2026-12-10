import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    java
    kotlin("jvm") version "2.5.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    id("org.jetbrains.compose") version "1.13.0"
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    sourceSets.main {
        kotlin.srcDir("../compose-prototype/src/commonMain/kotlin")
    }
}

sourceSets.main {
    java.setSrcDirs(listOf("src"))
    resources.setSrcDirs(listOf("resources", "../assets"))
    resources.include("icon-master.png", "seed-blocklist.txt", "dashboard.html")
}

tasks.compileJava {
    val shared = listOf(
        "DnsPacket", "Gravity", "HostsParser", "Blocklists", "WebAuth",
        "Retention", "AccentPalette", "ListFetchProgress", "ReverseLogReader", "SystemUpdateDomains",
    )
    source(shared.map { file("../src/com/dino/holeshield/$it.java") })
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
    options.encoding = "UTF-8"
}

val runtime = configurations.runtimeClasspath
val bundleRuntime = tasks.register<Sync>("bundleRuntime") {
    from(runtime)
    into(layout.buildDirectory.dir("lib"))
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

tasks.jar {
    dependsOn(bundleRuntime)
    archiveFileName.set("holeshield-desktop.jar")
    destinationDirectory.set(layout.buildDirectory)
    inputs.files(runtime)
    doFirst {
        manifest.attributes(
            "Main-Class" to "com.dino.holeshield.DesktopApp",
            "Class-Path" to runtime.get().files.sortedBy { it.name }.joinToString(" ") { "lib/${it.name}" },
        )
    }
}
