plugins { kotlin("jvm") }
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
dependencies {
    api("io.github.reandroid:ARSCLib:1.4.0")
    implementation("io.github.skylot:jadx-core:1.5.6")
    implementation("io.github.skylot:jadx-dex-input:1.5.6") {
        exclude(group = "com.android.tools.smali"); exclude(group = "com.google.guava")
    }
    implementation("com.android.tools.build:apksig:9.5.3")
    testImplementation(kotlin("test"))
}
tasks.test { useJUnitPlatform(); maxHeapSize = "512m"; testLogging { showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL } }
