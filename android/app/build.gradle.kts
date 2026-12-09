plugins {
    id("com.android.application")
}

val engineSo = rootProject.file("../libs/ghostwire/android/arm64-v8a/libghostwire.so")
val serviceConfig = rootProject.file("../resources/config.json")

android {
    namespace = "com.momentics.ghostwire"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.momentics.ghostwire"
        minSdk = 21
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.19"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isDebuggable = false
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

tasks.named("preBuild").configure {
    dependsOn(copyGhostWireConfig)
}
