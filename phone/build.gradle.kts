plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.mahmoudadel.masmirror"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.mahmoudadel.masmirror"
        minSdk = 26
        targetSdk = 34
        versionCode = 11
        versionName = "0.1.10"
    }

    val keystoreFile = rootProject.file(providers.gradleProperty("MAS_KEYSTORE_FILE").get())
    signingConfigs {
        create("shared") {
            storeFile = keystoreFile
            storePassword = providers.gradleProperty("MAS_KEYSTORE_PASSWORD").get()
            keyAlias = providers.gradleProperty("MAS_KEY_ALIAS").get()
            keyPassword = providers.gradleProperty("MAS_KEY_PASSWORD").get()
        }
    }

    buildTypes {
        debug { signingConfig = signingConfigs.getByName("shared") }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
        }
    }

    applicationVariants.all {
        outputs.all {
            val out = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            out.outputFileName = "MasMirror-${versionName}-${buildType.name}.apk"
        }
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/versions/9/module-info.class",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-stdlib:1.9.24")
    // Same certificate generation the SatLive client uses for the TV pairing identity.
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")
}
