import java.util.Properties

plugins {
    id("com.android.application")
}

val engineSo = rootProject.file("../libs/ghostwire/android/arm64-v8a/libghostwire.so")
val serviceConfig = rootProject.file("../resources/config.json")
val changelogFile = rootProject.file("../CHANGELOG.md")
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
val releaseKeystoreReady = keystorePropertiesFile.isFile
if (releaseKeystoreReady) {
    keystorePropertiesFile.inputStream().use(keystoreProperties::load)
}

android {
    namespace = "com.momentics.ghostwire"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.momentics.ghostwire"
        minSdk = 21
        targetSdk = 35
        versionCode = 2
        versionName = "1.0.19"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        if (releaseKeystoreReady) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isDebuggable = false
            if (releaseKeystoreReady) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets.getByName("main").jniLibs.setSrcDirs(
        listOf(rootProject.file("../libs/ghostwire/android"))
    )

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

android.applicationVariants.configureEach {
    outputs.configureEach {
        (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl)
            .outputFileName = "GhostWire.apk"
    }
}

val copyGhostWireConfig = tasks.register<Copy>("copyGhostWireConfig") {
    from(serviceConfig)
    into(layout.projectDirectory.dir("src/main/assets"))
    doFirst {
        if (!serviceConfig.isFile) {
            throw GradleException(
                "Нет ${serviceConfig}. Положите туда тот же config.json, что использует служба на Linux."
            )
        }
        if (!engineSo.isFile) {
            throw GradleException(
                "Нет ${engineSo}. Скачайте библиотеку: ./android/fetch-engine.sh"
            )
        }
        val text = serviceConfig.readText(Charsets.UTF_8)
        if (text.split("\"bind_address\"").size != 2) {
            throw GradleException("config.json должен содержать ровно один bind_address, сборка остановлена")
        }
        val root = groovy.json.JsonSlurper().parseText(text)
        if (root !is Map<*, *>) {
            throw GradleException("config.json не подходит для локального SOCKS, сборка остановлена")
        }
        val server = root["server"]
        if (server !is Map<*, *>) {
            throw GradleException("config.json не подходит для локального SOCKS, сборка остановлена")
        }
        val host = server["bind_address"] as? String
        val port = (server["port"] as? Number)?.toLong()
        val loopback = host == "127.0.0.1" || host == "::1" || (host != null && host.equals("localhost", ignoreCase = true))
        if (!loopback || port == null || port !in 1L..65535L) {
            throw GradleException("config.json слушает не loopback, сборка остановлена")
        }
    }
}

val copyChangelog = tasks.register<Copy>("copyChangelog") {
    from(changelogFile)
    into(layout.projectDirectory.dir("src/main/assets"))
    doFirst {
        if (!changelogFile.isFile) {
            throw GradleException("Нет ${changelogFile}.")
        }
    }
}

tasks.named("preBuild").configure {
    dependsOn(copyGhostWireConfig)
    dependsOn(copyChangelog)
}
