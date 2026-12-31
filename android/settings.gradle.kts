pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "LockdownChat"
include(":core", ":app")
// Every way to connect besides the server and normal Bluetooth
listOf("links", "links-android", "glue").forEach { include(":$it"); project(":$it").projectDir = file("links/$it") }
