plugins { id("org.jetbrains.kotlin.jvm") }
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
dependencies {
    api("com.squareup.okhttp3:okhttp:5.5.1")
    compileOnly("org.json:json:20251224")
    api("org.bouncycastle:bcprov-jdk18on:1.87")
    testImplementation(kotlin("test"))
    testImplementation("org.json:json:20251224")
}
tasks.test { useJUnitPlatform(); maxParallelForks = 3;  testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL } }
