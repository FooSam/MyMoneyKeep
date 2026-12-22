import groovy.json.JsonSlurper
import java.io.File
import java.util.Properties

val localProps = Properties().apply {
  val localPropsFile = file("${rootDir}/local.properties")
  if (localPropsFile.exists()) {
    localPropsFile.inputStream().use { load(it) }
  }
}

val versionJsonFile = file("${rootDir}/version.json")
val versionMap: Map<String, Any> = if (versionJsonFile.exists()) {
  @Suppress("UNCHECKED_CAST")
  (JsonSlurper().parseText(versionJsonFile.readText()) as? Map<String, Any>) ?: emptyMap()
} else {
  emptyMap()
}

val appVersion = (versionMap["APP_Version"] as? String) ?: "1.00.00.01"
val appProductName = (versionMap["APP_ProductName"] as? String) ?: "MyMoneyKeep"

val parsedVersionCode: Int = try {
  val parts = appVersion.split(".").mapNotNull { it.toIntOrNull() }
  if (parts.size == 4) {
    parts[0] * 1000000 + parts[1] * 10000 + parts[2] * 100 + parts[3]
  } else if (parts.isNotEmpty()) {
    parts.reduce { acc, i -> acc * 100 + i }
  } else {
    1
  }
} catch (e: Exception) {
  1
}

plugins {
  alias(libs.plugins.android.application)
  id("org.jetbrains.kotlin.android")
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.roborazzi)
  alias(libs.plugins.google.services)
  alias(libs.plugins.firebase.crashlytics)
}

android {
  namespace = "com.example"
  compileSdk = 36

  defaultConfig {
    applicationId = "com.aistudio.mymoneykeep.app"
    minSdk = 24
    targetSdk = 36
    versionCode = parsedVersionCode
    versionName = appVersion

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  lint {
    checkReleaseBuilds = false
    abortOnError = false
  }

  signingConfigs {
    val candidateKeystores = listOfNotNull(
      System.getenv("KEYSTORE_PATH")?.takeIf { it.isNotBlank() }?.let { file(it) },
      localProps.getProperty("RELEASE_STORE_FILE")?.takeIf { it.isNotBlank() }?.let { file(it) },
      file("${rootDir}/../../AppKeys/upload-key.jks"),
      file("D:/Work/Sam/Project/AppKeys/upload-key.jks"),
      file("${rootDir}/../AppKeys/upload-key.jks"),
      file("${rootDir}/my-upload-key.jks")
    )
    val keystoreFile = candidateKeystores.firstOrNull { it.exists() }
    val releaseStorePassword = System.getenv("STORE_PASSWORD")?.takeIf { it.isNotBlank() }
      ?: localProps.getProperty("RELEASE_STORE_PASSWORD")?.takeIf { it.isNotBlank() }
    val releaseKeyAlias = System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() }
      ?: localProps.getProperty("RELEASE_KEY_ALIAS")?.takeIf { it.isNotBlank() }
      ?: "upload"
    val releaseKeyPassword = System.getenv("KEY_PASSWORD")?.takeIf { it.isNotBlank() }
      ?: localProps.getProperty("RELEASE_KEY_PASSWORD")?.takeIf { it.isNotBlank() }

    if (keystoreFile != null && !releaseStorePassword.isNullOrBlank() && !releaseKeyPassword.isNullOrBlank()) {
      create("release") {
        storeFile = keystoreFile
        storePassword = releaseStorePassword
        keyAlias = releaseKeyAlias
        keyPassword = releaseKeyPassword
      }
    }

    create("debugConfig") {
      val debugStore = file("${rootDir}/debug.keystore")
      if (debugStore.exists()) {
        storeFile = debugStore
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
      }
    }
  }

  buildTypes {
    release {
      isCrunchPngs = true
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")

      // 優先使用正式 release 簽署金鑰；若無設定金鑰環境（如 CI 測試）則備退至 debug 簽署
      signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
    }
    debug {
      val debugSigning = signingConfigs.findByName("debugConfig")
      if (debugSigning != null && debugSigning.storeFile?.exists() == true) {
        signingConfig = debugSigning
      } else {
        signingConfig = signingConfigs.getByName("debug")
      }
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
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }

  packaging {
    resources {
      excludes += "META-INF/DEPENDENCIES"
    }
  }

}

abstract class CopyReleaseApkTask : DefaultTask() {
  @get:org.gradle.api.tasks.InputDirectory
  abstract val apkDir: org.gradle.api.file.DirectoryProperty

  @get:org.gradle.api.tasks.OutputDirectory
  abstract val outputDir: org.gradle.api.file.DirectoryProperty

  @get:org.gradle.api.tasks.Input
  abstract val productName: org.gradle.api.provider.Property<String>

  @get:org.gradle.api.tasks.Input
  abstract val productVersion: org.gradle.api.provider.Property<String>

  @org.gradle.api.tasks.TaskAction
  fun copyApk() {
    val outDir = outputDir.get().asFile
    outDir.mkdirs()
    val apkFiles = apkDir.get().asFileTree.matching {
      include("**/*.apk")
      exclude("**/apk_for_local_test/**")
    }.files

    println(">> [Copy Release APK] Found candidate APK files: " + apkFiles)
    val prodName = productName.get()
    val prodVer = productVersion.get()
    val releaseApk = apkFiles.firstOrNull { it.name.contains("release") || it.name.contains(prodName) }
      ?: apkFiles.firstOrNull()

    if (releaseApk != null) {
      val targetApk = File(outDir, "${prodName}-v${prodVer}-release.apk")
      val genericApk = File(outDir, "${prodName}.apk")
      releaseApk.copyTo(targetApk, overwrite = true)
      releaseApk.copyTo(genericApk, overwrite = true)
      println(">> [Copy Release APK] Successfully copied ${releaseApk.name} -> ${targetApk.absolutePath} (${targetApk.length()} bytes)")
    } else {
      println(">> [Copy Release APK] WARNING: No APK file found in build directory!")
    }
  }
}

val copyReleaseApk = tasks.register<CopyReleaseApkTask>("copyReleaseApk") {
  dependsOn("packageRelease")
  apkDir.set(layout.buildDirectory.dir("outputs/apk/release"))
  outputDir.set(file("${rootDir}/../Release"))
  productName.set(appProductName)
  productVersion.set(appVersion)
}

tasks.matching { it.name == "assembleRelease" }.configureEach {
  finalizedBy(copyReleaseApk)
}

abstract class CopyReleaseBundleTask : DefaultTask() {
  @get:org.gradle.api.tasks.InputDirectory
  abstract val bundleDir: org.gradle.api.file.DirectoryProperty

  @get:org.gradle.api.tasks.OutputDirectory
  abstract val outputDir: org.gradle.api.file.DirectoryProperty

  @get:org.gradle.api.tasks.Input
  abstract val productName: org.gradle.api.provider.Property<String>

  @get:org.gradle.api.tasks.Input
  abstract val productVersion: org.gradle.api.provider.Property<String>

  @org.gradle.api.tasks.TaskAction
  fun copyBundle() {
    val outDir = outputDir.get().asFile
    outDir.mkdirs()
    val aabFiles = bundleDir.get().asFileTree.matching {
      include("**/*.aab")
    }.files

    println(">> [Copy Release AAB] Found candidate AAB files: " + aabFiles)
    val prodName = productName.get()
    val prodVer = productVersion.get()
    val releaseAab = aabFiles.firstOrNull { it.name.contains("release") || it.name.contains(prodName) }
      ?: aabFiles.firstOrNull()

    if (releaseAab != null) {
      val targetAab = File(outDir, "${prodName}-v${prodVer}-release.aab")
      val genericAab = File(outDir, "${prodName}.aab")
      releaseAab.copyTo(targetAab, overwrite = true)
      releaseAab.copyTo(genericAab, overwrite = true)
      println(">> [Copy Release AAB] Successfully copied ${releaseAab.name} -> ${targetAab.absolutePath} (${targetAab.length()} bytes)")
    } else {
      println(">> [Copy Release AAB] WARNING: No AAB file found in build directory!")
    }
  }
}

val copyReleaseBundle = tasks.register<CopyReleaseBundleTask>("copyReleaseBundle") {
  dependsOn("packageReleaseBundle")
  bundleDir.set(layout.buildDirectory.dir("outputs/bundle/release"))
  outputDir.set(file("${rootDir}/../Release"))
  productName.set(appProductName)
  productVersion.set(appVersion)
}

tasks.matching { it.name == "bundleRelease" }.configureEach {
  finalizedBy(copyReleaseBundle)
}


// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  implementation(libs.firebase.crashlytics)
  implementation(libs.firebase.analytics)
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  // implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  // implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  // implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  // Firebase AI (Gemini SDK) 已移除：改用 OkHttp REST API 直接呼叫，不需 Firebase
  // implementation(libs.firebase.ai)
  // Firestore 未啟用：
  // implementation(libs.firebase.firestore)

  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services)
  implementation(libs.googleid)
  implementation(libs.play.services.auth)
  implementation(libs.google.api.client.android)
  implementation(libs.google.api.services.drive)
  implementation(libs.google.api.services.sheets)
  implementation(libs.play.services.ads)
  implementation(libs.mlkit.genai.prompt)
  // Firebase App Check 已移除：無 google-services.json，執行時初始化崩潰
  // implementation(libs.firebase.appcheck.recaptcha)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  testImplementation(libs.roborazzi)
  testImplementation(libs.roborazzi.compose)
  testImplementation(libs.roborazzi.junit.rule)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  "ksp"(libs.moshi.kotlin.codegen)
}
