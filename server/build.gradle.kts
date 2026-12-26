plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

val appVersion = rootProject.file("version.properties").readLines()
    .first { it.startsWith("versionName=") }
    .substringAfter('=')
    .trim()

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

application {
    mainClass.set("com.bobsdevattic.ipcamera.server.MainKt")
}

/** The programs that record and decode video. */
val ffmpeg: Configuration by configurations.creating { isTransitive = false }
val platform = if (System.getProperty("os.name").startsWith("Windows")) "windows-x86_64" else "linux-x86_64"

dependencies {
    implementation(project(":shared"))
    implementation(libs.json)
    implementation(libs.onnxruntime)
    "ffmpeg"(variantOf(libs.ffmpeg) { classifier(platform) })
    testImplementation(libs.junit)
}

tasks.processResources {
    from(rootProject.file("app/src/main/assets/labels.txt"), rootProject.file("app/src/main/assets/sound_labels.txt"))
    inputs.property("version", appVersion)
    filesMatching("version.txt") { expand("version" to appVersion) }
}

val detection = configurations.runtimeClasspath.map { files -> files.single { it.name.startsWith("onnxruntime") } }

val unpackFfmpeg by tasks.registering(Sync::class) {
    from({ zipTree(ffmpeg.singleFile) }) {
        include("org/bytedeco/ffmpeg/$platform/*")
        // Only needed to call it from Java.
        exclude("**/*jni*", "**/*.lib")
        eachFile { path = name }
    }
    includeEmptyDirs = false
    into(layout.buildDirectory.dir("ffmpeg"))
    doLast { destinationDir.listFiles()?.forEach { it.setExecutable(true) } }
}

/** The detection library without its parts for each system, which are most of it. */
val slimDetection by tasks.registering(Jar::class) {
    from({ zipTree(detection.get()) }) { exclude("META-INF/MANIFEST.MF", "ai/onnxruntime/native/**") }
    archiveFileName.set("onnxruntime.jar")
    destinationDirectory.set(layout.buildDirectory.dir("slim"))
}

/** Those parts for this system. The library would otherwise leave a copy behind each time it starts. */
val unpackDetection by tasks.registering(Sync::class) {
    from({ zipTree(detection.get()) }) {
        include("ai/onnxruntime/native/${if (platform.startsWith("win")) "win-x64" else "linux-x64"}/*")
        eachFile { path = name }
    }
    includeEmptyDirs = false
    into(layout.buildDirectory.dir("native"))
}

/** Everything that the installer's Java program consists of, in one folder. */
val program by tasks.registering(Sync::class) {
    dependsOn(unpackDetection)
    from(tasks.jar, slimDetection)
    from(configurations.runtimeClasspath) { exclude("onnxruntime*") }
    into(layout.buildDirectory.dir("program"))
}

tasks.jar { archiveFileName.set("ipcameraserver.jar") }

tasks.named<JavaExec>("run") {
    dependsOn(unpackFfmpeg)
    systemProperty("ipcamera.ffmpeg", layout.buildDirectory.dir("ffmpeg").get().asFile.path)
}

tasks.test {
    testLogging { showStandardStreams = true }
    // Its answer is about a server outside of this build.
    if (System.getenv("IPCAMERA_LIVE") != null) outputs.upToDateWhen { false }
    dependsOn(unpackFfmpeg)
    systemProperty("ipcamera.ffmpeg", layout.buildDirectory.dir("ffmpeg").get().asFile.path)
}
