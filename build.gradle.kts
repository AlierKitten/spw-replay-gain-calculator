import com.xuncorp.spw.workshop.gradle.PluginPermission
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("java-library")
    id("org.jetbrains.kotlin.kapt")
    alias(libs.plugins.jetbrains.kotlin.jvm)
    id("com.xuncorp.spw.workshop") version "0.1.0-dev23"
}

group = "com.alierkitten.spw.replaygain"
version = "1.1.0"

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

kotlin {
    jvmToolchain(25)
    compilerOptions {
        jvmTarget = JvmTarget.JVM_25
        freeCompilerArgs.add("-Xjvm-default=all")
    }
}

dependencies {
    // Provided by the Salt Player host
    compileOnly(kotlin("stdlib"))
    compileOnly(libs.spw.workshop.api)
    kapt(libs.spw.workshop.api)

    // Bundled into the .spmod
    implementation(libs.jaudiotagger)
    implementation(libs.sqlite.jdbc)

    // Built-in FFmpeg: JavaCV wrappers plus platform-native libraries, loaded in
    // process so no external ffmpeg executable is required. Exclude JavaCV's
    // unrelated transitive presets (OpenCV, Tesseract, etc.); only FFmpeg and
    // JavaCPP are needed here. Both desktop platforms share one .spmod.
    implementation(libs.javacv) {
        isTransitive = false
    }
    implementation(libs.javacpp)
    implementation(libs.ffmpeg)
    implementation(variantOf(libs.javacpp) { classifier("windows-x86_64") })
    implementation(variantOf(libs.javacpp) { classifier("linux-x86_64") })
    implementation(variantOf(libs.ffmpeg) { classifier("windows-x86_64") })
    implementation(variantOf(libs.ffmpeg) { classifier("linux-x86_64") })

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

spmod {
    PluginClass = "com.alierkitten.spw.replaygain.MainPlugin"
    PluginId = "com.alierkitten.spw.replaygain"
    PluginName = "ReplayGain Calculator"
    PluginDescription = "用于计算回放增益 / Tips: 计算完成后需手动刷新音乐库"
    PluginVersion = project.version.toString()
    PluginProvider = "alierkitten"
    PluginOpenSourceUrl = "https://github.com/AlierKitten/spw-replay-gain-calculator"
    PluginHasConfig = true
    PluginPermissions = listOf(PluginPermission.LIBRARY_READ)
}
