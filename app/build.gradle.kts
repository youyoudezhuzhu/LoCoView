import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

/**
 * 发布签名只从仓库外读取，密钥与口令不得提交：
 * 1. `-Plocoview.keystore.properties=<path>` 或环境变量 `LOCOVIEW_KEYSTORE_PROPERTIES`；
 * 2. 默认 `~/.locoview/keystore.properties`（storeFile / storePassword / keyAlias / keyPassword）。
 *
 * 文件缺失时 release 仍可构建，但产物是未签名 APK。
 */
val releaseSigningProps: Properties? = run {
    val override = providers.gradleProperty("locoview.keystore.properties").orNull
        ?: System.getenv("LOCOVIEW_KEYSTORE_PROPERTIES")
    val propsFile = override?.let(::File)
        ?: File(System.getProperty("user.home"), ".locoview/keystore.properties")
    if (!propsFile.isFile) null else Properties().apply {
        propsFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.jzh.locoview"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.jzh.locoview"
        minSdk = 29
        targetSdk = 36
        versionCode = 18
        versionName = "0.1.0-alpha.18"
        vectorDrawables { useSupportLibrary = true }
    }
    signingConfigs {
        if (releaseSigningProps != null) {
            create("release") {
                storeFile = File(releaseSigningProps.getProperty("storeFile"))
                storePassword = releaseSigningProps.getProperty("storePassword")
                keyAlias = releaseSigningProps.getProperty("keyAlias")
                keyPassword = releaseSigningProps.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            // 安装包体积优化：R8 删除未使用代码 + 资源压缩。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)

    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:network"))
    implementation(project(":core:storage"))
    implementation(project(":core:diagnostics"))
    implementation(project(":core:update"))
    implementation(project(":room:discovery"))
    implementation(project(":room:server"))
    implementation(project(":room:client"))
    implementation(project(":room:membership"))
    implementation(project(":room:chat"))
    implementation(project(":media:source"))
    implementation(project(":media:capture"))
    implementation(project(":media:encoder"))
    implementation(project(":media:transport"))
    implementation(project(":media:decoder"))
    implementation(project(":media:renderer"))
    implementation(project(":sync:clock"))
    implementation(project(":sync:audio"))
    implementation(project(":sync:video"))
    implementation(project(":sync:multi-device"))

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
