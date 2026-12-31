plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

// Ce module est essayé avec le vrai serveur, dans serveur/src/test.
dependencies {
    api(project(":protocole"))
    // La même bibliothèque JSON que celle fournie par Android.
    compileOnly("com.vaadin.external.google:android-json:0.0.20131108.vaadin1")
}
