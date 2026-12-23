import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

/**
 * 构建时间：优先用外部注入（CI 传 BUILD_TIME），否则取**构建那一刻**的本地时间。
 *
 * 旧实现默认 "dev"——每次构建都相同，装上后无法分辨「装的是哪一版」，
 * 排查时连新旧代码是否生效都判断不了，踩过一次实在的坑。
 */
val buildTime = providers.gradleProperty("buildTime")
    .orElse(providers.environmentVariable("BUILD_TIME"))
    .getOrElse(SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()))
val appVersionName = providers.gradleProperty("appVersionName").get()
val appVersionCode = providers.gradleProperty("appVersionCode").map(String::toInt).get()

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.z1812.hyperdock"
    compileSdk = 37

    buildFeatures {
        buildConfig = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging {
        resources {
            merges += "META-INF/xposed/*"
            excludes += "**"
        }
    }

    signingConfigs {
        create("release") {
            // 优先从环境变量读取（GitHub Actions 使用）
            val keystorePath = System.getenv("KEYSTORE_PATH") ?: ""
            val keystorePassword = System.getenv("KEYSTORE_PASSWORD") ?: ""
            val keyAlias = System.getenv("KEY_ALIAS") ?: ""
            val keyPassword = System.getenv("KEY_PASSWORD") ?: ""

            if (keystorePath.isNotEmpty()) {
                storeFile = file(keystorePath)
                storePassword = keystorePassword
                this.keyAlias = keyAlias
                this.keyPassword = keyPassword
            } else {
                // 回退到 keystore.properties 文件
                val propsFile = rootProject.file("keystore.properties")
                val props = Properties()
                if (propsFile.exists()) props.load(propsFile.inputStream())
                storeFile = props.getProperty("storeFile")?.let { file(it) }
                storePassword = props.getProperty("storePassword") ?: ""
                this.keyAlias = props.getProperty("keyAlias") ?: ""
                this.keyPassword = props.getProperty("keyPassword") ?: ""
            }
        }
    }

    defaultConfig {
        applicationId = "io.github.z1812.hyperdock"
        minSdk = 35
        targetSdk = 37
        versionCode = appVersionCode
        // 版本名带上构建时间：装完在「应用信息」里就能确认装的是哪一次构建，
        // 不再出现「装了新包、跑的却是旧代码」这种无从判断的局面
        versionName = "$appVersionName+$buildTime"
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
    }

    buildTypes {
        debug {
            // 不用 ~/.android/debug.keystore：某些受限环境（如沙箱）无法在其中建 .lock 文件，
            // validateSigningDebug 会直接失败。仓库内自带一份标准调试证书（DN 见下），
            // 口令是公开的安卓默认值，不含任何个人凭据，可安全版本化。
            // 老工作副本里的 _work/sign/debug.keystore 仍作回退，避免影响已有装配。
            signingConfig = signingConfigs.create("localDebug") {
                storeFile = rootProject.file(
                    if (rootProject.file("signing/debug.keystore").exists()) {
                        "signing/debug.keystore"
                    } else {
                        "_work/sign/debug.keystore"
                    },
                )
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
        release {
            val releaseSigning = signingConfigs.getByName("release")
            signingConfig = if (releaseSigning.storeFile != null && releaseSigning.storeFile!!.exists()) {
                releaseSigning
            } else {
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        create("releaseFast") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            isShrinkResources = false
            matchingFallbacks += "release"
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21
    }
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.foundation.android)
    implementation(libs.miuix.ui)
    implementation(libs.miuix.preference)
    implementation(libs.miuix.icons)
    implementation(libs.miuix.blur)
    compileOnly(libs.libxposed.api)
    implementation(libs.libxposed.service)
    implementation("org.luckypray:dexkit:2.2.0")

    // 日志的脱敏/轮转是纯逻辑，用 JVM 单测锁住回归
    testImplementation(libs.junit)
}
