import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

// Erkennungslogik wird direkt aus dem Android-Modul mitkompiliert (reines Kotlin/Java, keine Android-APIs)
kotlin {
    sourceSets.named("main") {
        kotlin.srcDir("../app/src/main/java/com/mqaidentify/app/domain/model")
        kotlin.srcDir("../app/src/main/java/com/mqaidentify/app/domain/detector")
        kotlin.srcDir("../app/src/main/java/com/mqaidentify/app/domain/authenticity")
        kotlin.srcDir("../app/src/main/java/com/mqaidentify/app/data/decoder")
        kotlin.srcDir("../app/src/main/java/com/mqaidentify/app/ui/theme")
        // Android-Teile ausschließen (Desktop hat eigenen Analyzer ohne Context/Uri/MediaCodec)
        kotlin.exclude("**/FlacMqaAnalyzer.kt", "**/MediaCodecFlacDecoder.kt", "**/Theme.kt")
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.jflac.codec)
}

compose.desktop {
    application {
        mainClass = "com.mqaidentify.desktop.MainKt"
        jvmArgs += listOf("-Xdock:name=MQA Identify")
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Deb)
            packageName = "MQA Identify"
            packageVersion = "0.5.1"
            macOS {
                // macOS verlangt für DMG eine Major-Version > 0 (nur Bundle-Version, nicht die App-Version)
                packageVersion = "1.0.0"
                bundleID = "com.mqaidentify.desktop"
                iconFile.set(project.file("icon.icns"))
            }
        }
    }
}
