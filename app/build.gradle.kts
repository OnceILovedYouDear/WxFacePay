import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
}

// 正式发布签名密钥配置（严禁提交密钥文件至仓库）。
// 优先从 .keystore/keystore.properties、根目录 keystore.properties 或环境变量加载；
// 执行 Release 构建时必须提供正式版签名密钥，绝不静默回退 debug 签名。
val keystoreProps = Properties().apply {
    val candidates = listOf(
        rootProject.file(".keystore/keystore.properties"),
        rootProject.file("keystore.properties")
    )
    for (f in candidates) {
        if (f.exists()) {
            FileInputStream(f).use { load(it) }
            break
        }
    }
}

fun signingValue(envKey: String, propKey: String): String? =
    System.getenv(envKey)?.takeIf { it.isNotBlank() }
        ?: keystoreProps.getProperty(propKey)?.takeIf { it.isNotBlank() }

val releaseStoreFilePath = signingValue("WXFACEPAY_STORE_FILE", "storeFile")
val releaseStorePassword = signingValue("WXFACEPAY_STORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingValue("WXFACEPAY_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingValue("WXFACEPAY_KEY_PASSWORD", "keyPassword")
val releaseStoreFileObj = releaseStoreFilePath?.let { rootProject.file(it) }
val hasReleaseKeystore = releaseStoreFileObj != null
        && releaseStoreFileObj.exists()
        && releaseStorePassword != null
        && releaseKeyAlias != null
        && releaseKeyPassword != null

android {
    namespace = "com.wxfacepay"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.wxfacepay"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = releaseStoreFileObj
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    buildFeatures {
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module", "kotlin/**")
    }
}

tasks.configureEach {
    if (name == "assembleRelease" || name == "packageRelease") {
        doFirst {
            if (!hasReleaseKeystore) {
                throw GradleException(
                    "Official release keystore is required for release builds; " +
                            "refusing to fall back to debug signing."
                )
            }
        }
    }
}

dependencies {
    compileOnly(files("libs/libxposed-api-102.jar"))
    implementation(files("libs/libxposed-interface-102.jar"))
    testImplementation("junit:junit:4.13.2")
}
