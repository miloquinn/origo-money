plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "xin.origo.money"
    compileSdk = 36
    defaultConfig {
        applicationId = "xin.origo.money"
        minSdk = 26
        targetSdk = 36
        versionCode = 38
        versionName = "1.11.0"
        buildConfigField("String", "API", "\"https://money.origo.xin/api\"")
        // 新版清单和安装包只从这些目录读取，按顺序尝试。
        buildConfigField("String", "UPDATE_ROOTS", "\"https://money.origo.xin/assets/android/,https://github.com/miloquinn/origo-money/releases/download/\"")
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            val local = providers.gradleProperty("moneyApi").getOrElse("http://10.0.2.2:4297/api")
            require(Regex("""http://(10\.0\.2\.2|127\.0\.0\.1|localhost):[0-9]{1,5}/api""").matches(local)) {
                "调试服务须使用模拟器宿主或回环地址"
            }
            buildConfigField("String", "API", "\"$local\"")
            buildConfigField("String", "UPDATE_ROOTS", "\"${local.removeSuffix("api")}update/\"")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    androidResources { localeFilters += "zh-rCN" }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.02.00"))
    implementation("io.github.feice11:mochi-compose:0.8.5")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20180813")
}
