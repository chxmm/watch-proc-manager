import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.watch.procmanager"
    compileSdk = 34

    defaultConfig {
        // 应用身份：com.watch.xmm.procmanager（v1.8.1 起更换包名）
        // namespace（代码包名）仍为 com.watch.procmanager，不涉及源码改动
        applicationId = "com.watch.xmm.procmanager"
        // 放宽到 API 28（Android 9），以兼容 OPPO Watch 等采用较旧 Android 底层的手表；
        // Shizuku 本身支持 Android 6+，用电脑 adb 启动即可
        minSdk = 28
        targetSdk = 34
        versionCode = 320
        versionName = "3.2.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 用调试证书签名，release 包可直接安装（且运行比 debug 包快得多）
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // 按约定优化体积：classes.dex 使用传统压缩（Deflate），换取更小的安装包
        dex {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation("androidx.wear.compose:compose-material:1.3.1")
    implementation("androidx.wear.compose:compose-foundation:1.3.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")

    // Shizuku：通过 ADB/无线调试以 shell 身份执行命令
    val shizukuVersion = "13.1.5"
    implementation("dev.rikka.shizuku:api:$shizukuVersion")
    implementation("dev.rikka.shizuku:provider:$shizukuVersion")
    // 底层 IShizukuService / IRemoteProcess 接口（13.1.x 起需显式引入）
    implementation("dev.rikka.shizuku:aidl:$shizukuVersion")
}
