plugins { id("com.android.application") }

android {
    namespace = "fakemap"
    compileSdk = 35
    defaultConfig { minSdk = 26; targetSdk = 35; versionCode = 1; versionName = "1" }
    flavorDimensions += "map"
    productFlavors {
        create("naver") { dimension = "map"; applicationId = "com.nhn.android.nmap"; manifestPlaceholders["mapScheme"] = "nmap" }
        create("kakao") { dimension = "map"; applicationId = "net.daum.android.map"; manifestPlaceholders["mapScheme"] = "kakaomap" }
    }
}
