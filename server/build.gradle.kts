import java.net.URI
import java.security.MessageDigest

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
    implementation(libs.mail)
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

/** The large models, from where their authors publish them. They are checked, so nobody can put in others. */
val models by tasks.registering {
    val folder = layout.buildDirectory.dir("models")
    val yolox = "https://github.com/Megvii-BaseDetection/YOLOX/releases/download/0.1.1rc0"
    val plates = "https://github.com/ankandrew"
    val files = listOf(
        Triple("yolox_s.onnx", "$yolox/yolox_s.onnx", "c5c2d13e59ae883e6af3b45daea64af4833a4951c92d116ec270d9ddbe998063"),
        Triple("yolox_m.onnx", "$yolox/yolox_m.onnx", "21ff6cfdeb53b013bac2249599e55f00bff3cfdfdab37ed7a4620818c1d15b3f"),
        Triple(
            "plates.onnx",
            "$plates/open-image-models/releases/download/assets/yolo-v9-t-384-license-plates-end2end.onnx",
            "888397b96d761c89db40bc9c305838e8652660f5e282c2cadebbe8d2951a77a8",
        ),
        Triple(
            "plate_text.onnx",
            "$plates/cnn-ocr-lp/releases/download/arg-plates/cct_s_v1_global.onnx",
            "5c95b3231fff415b05cb48a3a39fab7c009364c2ee441bef092e0162ab75ea74",
        ),
        Triple(
            "zipformer.onnx",
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/audio-tagging-models/" +
                "sherpa-onnx-zipformer-small-audio-tagging-2024-04-15.tar.bz2",
            "69304b8a1b96bbe6b7d16c24079f0732c65faf3568a14cb82a8238c709afe76c",
        ),
    )
    inputs.property("files", files.map { it.toList() })
    outputs.dir(folder)
    doLast {
        for ((name, address, expected) in files) {
            val file = folder.get().file(name).asFile
            fun hash() = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
            if (file.exists() && hash() == expected) continue
            val download = File(temporaryDir, name)
            URI(address).toURL().openStream().use { input -> download.outputStream().use { input.copyTo(it) } }
            if (address.endsWith(".bz2")) {
                val inside = tarTree(resources.bzip2(download)).matching { include("**/model.int8.onnx") }.singleFile
                inside.copyTo(file, overwrite = true)
            } else {
                download.copyTo(file, overwrite = true)
            }
            download.delete()
            if (hash() != expected) {
                file.delete()
                throw GradleException("$name is not the expected file")
            }
        }
    }
}

/**
 * The program that copies files to storage services. It is built from its published source, which Go checks against
 * the public list of checksums (sum.golang.org).
 */
val rclone by tasks.registering(Exec::class) {
    val folder = layout.buildDirectory.dir("rclone")
    val version = "v1.76.1"
    inputs.property("version", version)
    outputs.dir(folder)
    environment("GOBIN", folder.get().asFile.path)
    environment("CGO_ENABLED", "0")
    environment("GOTOOLCHAIN", "auto")
    workingDir = temporaryDir
    commandLine("go", "install", "-trimpath", "-ldflags", "-s -w", "github.com/rclone/rclone@$version")
}

/** Everything that the installer's Java program consists of, in one folder. */
val program by tasks.registering(Sync::class) {
    dependsOn(unpackDetection, models, rclone)
    from(tasks.jar, slimDetection)
    from(configurations.runtimeClasspath) { exclude("onnxruntime*") }
    into(layout.buildDirectory.dir("program"))
}

tasks.jar { archiveFileName.set("ipcameraserver.jar") }

tasks.named<JavaExec>("run") {
    dependsOn(unpackFfmpeg, models, rclone)
    systemProperty("ipcamera.ffmpeg", layout.buildDirectory.dir("ffmpeg").get().asFile.path)
    systemProperty("ipcamera.models", layout.buildDirectory.dir("models").get().asFile.path)
    systemProperty("ipcamera.rclone", layout.buildDirectory.dir("rclone").get().asFile.path)
}

tasks.test {
    testLogging { showStandardStreams = true }
    // Its answer is about a server outside of this build.
    if (System.getenv("IPCAMERA_LIVE") != null) outputs.upToDateWhen { false }
    dependsOn(unpackFfmpeg, models, rclone)
    systemProperty("ipcamera.ffmpeg", layout.buildDirectory.dir("ffmpeg").get().asFile.path)
    systemProperty("ipcamera.models", layout.buildDirectory.dir("models").get().asFile.path)
    systemProperty("ipcamera.rclone", layout.buildDirectory.dir("rclone").get().asFile.path)
}
