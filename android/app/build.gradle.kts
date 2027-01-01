import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
// Extra languages live in local/, which is not part of the repository. Without it the app is English only.
val local = rootProject.file("local")
val languages = listOf("en") + local.resolve("res").list().orEmpty().filter { it.startsWith("values-") }.map { it.removePrefix("values-") }
android {
    namespace = "chat.lockdown.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "chat.lockdown.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 11
        versionName = "0.9.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // A build takes updates of its own edition only, so a local one is never replaced by the published one
        buildConfigField("String", "EDITION", if (languages.size > 1) "\"local\"" else "\"public\"")
        buildConfigField("String", "LANGUAGES", "\"${languages.joinToString(",")}\"")
    }
    // The release key lives outside the code. Without it the release build is unsigned, see README.
    val signing = Properties().apply { System.getenv("LOCKDOWN_SIGNING")?.let { f -> file(f).inputStream().use(::load) } }
    if (signing.isNotEmpty()) signingConfigs { create("official") {
        storeFile = file(signing.getProperty("lockdownKeystore")); storePassword = signing.getProperty("lockdownKeystorePassword"); keyAlias = "lockdown"; keyPassword = storePassword
    } }
    buildTypes { release { signingConfig = signingConfigs.findByName("official"); isMinifyEnabled = false } }
    androidResources { localeFilters += languages }
    if (languages.size > 1) {
        sourceSets["main"].res.directories += local.resolve("res").path
        sourceSets["main"].assets.directories += local.resolve("assets").path
        sourceSets["test"].kotlin.directories += local.resolve("test").path
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    packaging { resources { excludes += listOf("META-INF/versions/**", "META-INF/*.md", "org/bouncycastle/pqc/**") } }
    testOptions { unitTests { isIncludeAndroidResources = true; all { it.maxParallelForks = 2 } } }
}
// Notes for compilers only, nothing that runs
configurations.configureEach { listOf("org.checkerframework", "com.google.j2objc", "com.google.code.findbugs").forEach { exclude(it) } }
dependencies {
    implementation(project(":core"))
    implementation(project(":links"))
    implementation(project(":links-android"))
    implementation(project(":glue"))
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("net.zetetic:sqlcipher-android:4.22.0")
    implementation("androidx.sqlite:sqlite:2.7.0")
    implementation("com.google.zxing:core:3.6.0")
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0")
    implementation("androidx.media3:media3-transformer:1.11.2")
    implementation("androidx.media3:media3-effect:1.11.2")
    implementation("androidx.media3:media3-common:1.11.2")
    implementation("androidx.media3:media3-muxer:1.11.2")
    testImplementation("androidx.sqlite:sqlite-framework:2.7.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
