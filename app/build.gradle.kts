plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = (System.getenv("VERSION_CODE") ?: "1").toInt()

android {
    namespace = "dev.renanct.btradar"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.renanct.btradar"
        minSdk = 26
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    // Chave de assinatura vem de variaveis de ambiente (secrets do GitHub Actions).
    // Sem elas, assina com a chave debug padrao.
    val ksFile = System.getenv("KEYSTORE_FILE")
    val ksPass = System.getenv("KEYSTORE_PASSWORD")
    val hasKey = !ksFile.isNullOrBlank() && !ksPass.isNullOrBlank() && file(ksFile).exists()

    signingConfigs {
        if (hasKey) {
            create("radar") {
                storeFile = file(ksFile!!)
                storePassword = ksPass
                keyAlias = System.getenv("KEY_ALIAS") ?: "radarbt"
                keyPassword = ksPass
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = if (hasKey) signingConfigs.getByName("radar") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}
