plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.sea.quicklog"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.sea.quicklog"
        minSdk = 26
        targetSdk = 34
        versionCode = 18
        versionName = "2.7.1"
    }

    // APK 输出文件名带应用名和版本号，无需手动重命名
    applicationVariants.all {
        outputs.all {
            val output = this as com.android.build.gradle.internal.api.BaseVariantOutputImpl
            output.outputFileName = "个人运行日志-$versionName.apk"
        }
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file("quicklog.keystore")
            storePassword = "quicklog2026"
            keyAlias = "quicklog"
            keyPassword = "quicklog2026"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // 设置界面要显示 BuildConfig.VERSION_NAME
    buildFeatures {
        buildConfig = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    // HTML 解析（导出 Word 时用），纯 Java，Android 友好
    implementation("org.jsoup:jsoup:1.18.1")
    testImplementation("junit:junit:4.13.2")
    // 单元测试里 Android 的 org.json 只是空壳（调用即抛 not mocked），
    // 换成真实现，AiClient 的 JSON/SSE 解析才能在 JVM 上验证。不影响 APK。
    testImplementation("org.json:json:20240303")
}
