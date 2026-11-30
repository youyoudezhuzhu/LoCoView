pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "LoCoView"

include(":app")
include(":core:model")
include(":core:common")
include(":core:network")
include(":core:storage")
include(":core:diagnostics")
include(":core:design")
include(":room:membership")
include(":room:chat")
include(":room:discovery")
include(":room:server")
include(":room:client")
include(":media:source")
include(":media:capture")
include(":media:encoder")
include(":media:transport")
include(":media:decoder")
include(":media:renderer")
include(":sync:clock")
include(":sync:audio")
include(":sync:video")
include(":sync:multi-device")
include(":feature:profile")
include(":feature:home")
include(":feature:room")
include(":feature:player")
include(":feature:settings")
