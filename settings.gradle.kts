pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "BeyGram-KMP"
include(":composeApp", ":androidApp")
for (name in listOf("music-core","ghost-core","design-ui")) {
    if (file("$name/build.gradle.kts").isFile) include(":$name")
}
include(":update-core")
