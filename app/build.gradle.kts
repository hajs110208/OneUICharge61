plugins {
    id("com.android.application")
}

// 버전: -PversionName=x.y.z 로 덮어쓸 수 있고, 없으면 gradle.properties 의 VERSION_NAME 사용
val appVersionName: String = (findProperty("versionName") ?: findProperty("VERSION_NAME") ?: "0.0.0").toString()

// x.y.z -> x*10000 + y*100 + z (릴리스마다 단조 증가)
val appVersionCode: Int = appVersionName.split(".", "-").take(3).let { parts ->
    val n = parts.map { it.toIntOrNull() ?: 0 } + List(3) { 0 }
    n[0] * 10000 + n[1] * 100 + n[2]
}.coerceAtLeast(1)

android {
    namespace = "com.hajs110208.oldchargeanim"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.hajs110208.oldchargeanim"
        minSdk = 29
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersionName
    }

    // 릴리스 키스토어: CI 시크릿이 있으면 사용, 없으면 디버그 키로 서명
    // (고정 키로 서명해야 이전 버전 위에 덮어쓰기 설치가 가능합니다)
    val keystorePath: String? = System.getenv("KEYSTORE_FILE")
    signingConfigs {
        if (!keystorePath.isNullOrBlank() && file(keystorePath).exists()) {
            create("ci") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("ci") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Xposed API는 LSPosed가 런타임에 제공하므로 컴파일 시에만 필요 (APK에 포함되지 않음)
    compileOnly(project(":xposed-stub"))
}
