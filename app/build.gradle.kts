import groovy.json.JsonSlurper
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val cle = Properties().apply {
    val f = rootProject.file("cle.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "sewachat.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sewa.sms"
        minSdk = 26
        targetSdk = 35
        versionCode = 6
        versionName = "2.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Sans ce fichier, l'application se construit et fonctionne, mais ne peut pas être réveillée.
        val google = file("google-services.json")
        if (google.exists()) {
            val o = JsonSlurper().parse(google) as Map<*, *>
            val projet = o["project_info"] as Map<*, *>
            val client = (o["client"] as List<*>).map { it as Map<*, *> }.first { ((it["client_info"] as Map<*, *>)["android_client_info"] as Map<*, *>)["package_name"] == applicationId }
            resValue("string", "project_id", projet["project_id"] as String)
            resValue("string", "gcm_defaultSenderId", projet["project_number"] as String)
            resValue("string", "google_app_id", (client["client_info"] as Map<*, *>)["mobilesdk_app_id"] as String)
            resValue("string", "google_api_key", ((client["api_key"] as List<*>).first() as Map<*, *>)["current_key"] as String)
        }
    }

    signingConfigs {
        if (cle.isNotEmpty()) create("publication") {
            storeFile = rootProject.file(cle.getProperty("storeFile"))
            storePassword = cle.getProperty("storePassword")
            keyAlias = cle.getProperty("keyAlias")
            keyPassword = cle.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("publication") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        resources.excludes += listOf("META-INF/versions/9/**", "META-INF/*.kotlin_module", "org/bouncycastle/**")
        jniLibs.useLegacyPackaging = false
    }
    lint {
        // SewaSMS est installée hors du Play Store, qui réserve ces autorisations aux applications SMS par défaut.
        disable += listOf("BatteryLife", "ProtectedPermissions")
        // Fausse alerte : la valeur est bien affectée, mais le contrôle ne la voit pas à côté d'un withContext.
        disable += "ProduceStateDoesNotAssignValue"
        textReport = true
    }
    // La vraie base passe les mêmes scénarios que la base en mémoire.
    sourceSets["androidTest"].kotlin.srcDir(rootProject.file("protocole/src/scenarios/kotlin"))
    sourceSets["androidTest"].assets.srcDir(rootProject.file("codec/src/androidTest/assets"))
}

dependencies {
    implementation(project(":protocole"))
    implementation(project(":liaison"))
    implementation(project(":codec"))
    implementation(project(":transport"))
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.firebase:firebase-messaging:24.1.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
