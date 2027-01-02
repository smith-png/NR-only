plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
}

val appVersion = listOf(System.getenv("RELEASE_TAG"), System.getenv("GITHUB_REF_NAME"))
  .map { it.orEmpty().removePrefix("v") }
  .firstOrNull { it.matches(Regex("\\d+\\.\\d{1,2}\\.\\d{1,2}")) } ?: "1.0.0"
val v = appVersion.split(".").map { it.toInt() }

android {
  namespace = "com.smith.nrswitch"
  compileSdk { version = release(37) { minorApiLevel = 0 } }
  defaultConfig {
    applicationId = "com.smith.nrswitch"
    minSdk = 26
    targetSdk = 37
    versionCode = v[0] * 10_000 + v[1] * 100 + v[2]
    versionName = appVersion
  }
  signingConfigs {
    create("release") {
      storeFile = file(System.getenv("KEYSTORE_PATH") ?: "$rootDir/my-upload-key.jks")
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
  }
  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("release")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures { compose = true }
}

dependencies {
  implementation(platform(libs.bom))
  implementation(libs.activity)
  implementation(libs.material3)
  implementation(libs.core.ktx)
  implementation(libs.lifecycle.compose)
  implementation(libs.camera.camera2)
  implementation(libs.camera.lifecycle)
  implementation(libs.camera.view)
  implementation(libs.zxing.core)
  implementation(libs.coroutines.android)
  implementation(libs.shizuku.api)
  implementation(libs.shizuku.provider)
}
