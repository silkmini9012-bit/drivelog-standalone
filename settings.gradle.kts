pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "DriveLogStandalone"
include(":app")
// 길찾기 검사용 가짜 지도 앱 (가상 폰 검사에서만 만든다. 배포되는 앱에는 안 들어감)
if (System.getenv("FAKEMAP") == "1") include(":fakemap")
