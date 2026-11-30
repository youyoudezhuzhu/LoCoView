plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.jzh.locoview.feature.room"
    compileSdk = 36

    defaultConfig {
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
    }
    buildFeatures { compose = true }
}

dependencies {
    api(project(":core:design"))
    api(project(":core:model"))
    api(project(":core:common"))
    api(project(":room:client"))
    api(project(":room:server"))
    api(project(":room:chat"))
    api(project(":media:capture"))
    api(project(":media:encoder"))
    api(project(":media:transport"))
    api(project(":sync:multi-device"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    // @Preview 注解来自这个制品（不是第三方库，是 Compose BOM 自带的标准构件，
    // 版本由 BOM 统一管理）。没有它 @Preview 无法编译；它不参与运行时，
    // 也不会因为引入它而多打包任何代码。
    implementation(libs.androidx.compose.ui.tooling.preview)
}
