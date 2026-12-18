plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val keystorePath: String? = System.getenv("ANDROID_KEYSTORE_PATH")
val keystorePassword: String? = System.getenv("ANDROID_SIGNING_PASSWORD")
val hasReleaseKey = !keystorePath.isNullOrBlank() && !keystorePassword.isNullOrBlank()

android {
    namespace = "com.osmaicoach.collector"
    compileSdk = 35

    defaultConfig {
        // Mesmo applicationId do app anterior: o APK novo atualiza o antigo (se a assinatura for a mesma).
        applicationId = "com.osmaicoach.collector"
        minSdk = 30
        targetSdk = 35
        val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionCode = (System.currentTimeMillis() / 60000L).toInt()
        versionName = "5.0.$runNumber"
        // só aparelhos 64-bit ARM (celulares atuais): as bibliotecas nativas do ML Kit (rosto/segmentação/OCR) de x86 e 32-bit dobravam o APK
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    buildFeatures { compose = true }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = "osmcoach"
                keyPassword = keystorePassword
            }
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    testOptions { unitTests.isReturnDefaultValues = true; unitTests.isIncludeAndroidResources = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.01.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:face-detection:16.1.7")   // acha o rosto para enquadrar a foto do jogador
    implementation("com.caverock:androidsvg-aar:1.4")   // desenha os escudos SVG do repositório football-logos
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")   // busca semanal de dicas (trabalho único, só com rede)
    ksp("androidx.room:room-compiler:2.6.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
    testImplementation("org.robolectric:robolectric:4.14.1")   // Room real em memória nos testes de integração (só nos testes)
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("org.xerial:sqlite-jdbc:3.46.1.0")   // testa o esquema/consultas da Base Mundial com SQLite de verdade (só nos testes)
}

// Robolectric offline (sandbox sem acesso do JVM ao Maven): ROBOLECTRIC_DIR aponta para a pasta com o android-all-instrumented já baixado. Na CI fica vazio e ele baixa sozinho.
tasks.withType<Test>().configureEach {
    System.getenv("ROBOLECTRIC_DIR")?.takeIf { it.isNotBlank() }?.let {
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.dependency.dir", it)
    }
}
