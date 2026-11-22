import org.apache.tools.ant.taskdefs.condition.Os
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.io.File
import java.io.FileInputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Properties
import kotlin.math.sign

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.google.services)
    alias(libs.plugins.firebase.crashlytics)
}

private data class LocalBuildMeta(
    val buildDate: String,
    val buildNumber: Int,
)

private val isGithubActionsBuild = System.getenv("GITHUB_ACTIONS") == "true"
private val localBuildAbis = listOf("arm64-v8a")
private val githubActionsBuildAbis = listOf("arm64-v8a", "x86_64")

private fun shouldBumpLocalBuildNumber(taskNames: List<String>): Boolean {
    if (taskNames.isEmpty()) return false

    val buildTaskKeywords = listOf("assemble", "bundle", "package", "install", "build")
    return taskNames.any { taskName ->
        val normalizedTaskName = taskName.lowercase()
        buildTaskKeywords.any(normalizedTaskName::contains)
    }
}

private fun resolveLocalBuildMeta(
    versionFile: File,
    shouldBump: Boolean,
): LocalBuildMeta {
    val today = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) // yyyyMMdd
    val props = Properties()

    if (versionFile.exists()) {
        FileInputStream(versionFile).use(props::load)
    }

    val savedDate = props.getProperty("BUILD_DATE")
    val savedNumber = props.getProperty("BUILD_NUMBER")?.toIntOrNull()?.coerceAtLeast(0) ?: 0
    val todayBaseNumber = if (savedDate == today) savedNumber else 0
    val resolvedNumber = when {
        shouldBump -> todayBaseNumber + 1
        todayBaseNumber > 0 -> todayBaseNumber
        else -> 1
    }

    if (shouldBump) {
        props.setProperty("BUILD_DATE", today)
        props.setProperty("BUILD_NUMBER", resolvedNumber.toString())
        versionFile.parentFile?.mkdirs()
        versionFile.outputStream().use { output ->
            props.store(output, "Auto-generated local build metadata.")
        }
    }

    return LocalBuildMeta(
        buildDate = today,
        buildNumber = resolvedNumber,
    )
}

// 本地打包元数据只用于 APK 文件名，不写入 versionName，避免每次构建都改应用版本信息。
private val localBuildMetaForApkName: LocalBuildMeta? = if (!isGithubActionsBuild) {
    resolveLocalBuildMeta(
        versionFile = rootProject.file("app/version.properties"),
        shouldBump = shouldBumpLocalBuildNumber(gradle.startParameter.taskNames),
    )
} else {
    null
}

android {
    namespace = "me.rerere.rikkahub"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    // AGP 9.2 默认要求 NDK r28c；显式钉死已安装的版本，避免 AGP 联网尝试安装
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "lastchat.rikkafork.cocolal"
        minSdk = 31
        targetSdk = 36
        // 固定版本号：需高于历史时间戳方案水位（约 343 万），保证可覆盖安装旧包。
        // 以后真正发版时再手动递增。
        versionCode = 3_500_003
        versionName = "1.5.3"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += if (isGithubActionsBuild) githubActionsBuildAbis else localBuildAbis
        }
        externalNativeBuild {
            cmake {
                cppFlags += ""
            }
        }
    }

    // 让未被 mock 的 android.util.Log 等方法返回默认值而非抛异常，
    // 便于纯逻辑单测调用触及 Log 的工具函数（如 WebdavSync 的 addDirectoryToZip）。
    testOptions {
        unitTests {
            isReturnDefaultValues = true
            isIncludeAndroidResources = true
        }
    }

    flavorDimensions += "channel"
    productFlavors {
        create("plus") {
            dimension = "channel"
            applicationIdSuffix = ".plus"
        }
        create("exp") {
            dimension = "channel"
            applicationIdSuffix = ".exp"
        }
    }

    splits {
        abi {
            // 统一通过下面的 ndk.abiFilters 过滤 ABI；AGP 不允许 ndk 与 splits
            // 的 ABI 过滤重叠，因此这里关闭 splits，由 ndk 作为唯一 ABI 闸门。
            isEnable = false
            reset()
            val buildAbis = if (isGithubActionsBuild) githubActionsBuildAbis else localBuildAbis
            include(*buildAbis.toTypedArray())
            isUniversalApk = isGithubActionsBuild
        }
    }

    signingConfigs {
        create("release") {
            val localProperties = Properties()
            val localPropertiesFile = rootProject.file("local.properties")

            if (localPropertiesFile.exists()) {
                localProperties.load(FileInputStream(localPropertiesFile))

                val storeFilePath = localProperties.getProperty("storeFile")
                val storePasswordValue = localProperties.getProperty("storePassword")
                val keyAliasValue = localProperties.getProperty("keyAlias")
                val keyPasswordValue = localProperties.getProperty("keyPassword")

                if (storeFilePath != null && storePasswordValue != null &&
                    keyAliasValue != null && keyPasswordValue != null
                ) {
                    storeFile = file(storeFilePath)
                    storePassword = storePasswordValue
                    keyAlias = keyAliasValue
                    keyPassword = keyPasswordValue
                }
            }
        }
    }

    buildTypes {
        release {
            // Use release signing if configured, otherwise fall back to debug signing
            val releaseSigningConfig = signingConfigs.findByName("release")
            if (releaseSigningConfig?.storeFile != null && releaseSigningConfig.storeFile?.exists() == true) {
                signingConfig = releaseSigningConfig
            } else {
                signingConfig = signingConfigs.getByName("debug")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            buildConfigField("String", "VERSION_NAME", "\"${android.defaultConfig.versionName}\"")
            buildConfigField("String", "VERSION_CODE", "\"${android.defaultConfig.versionCode}\"")
        }
        debug {

            buildConfigField("String", "VERSION_NAME", "\"${android.defaultConfig.versionName}\"")
            buildConfigField("String", "VERSION_CODE", "\"${android.defaultConfig.versionCode}\"")
        }
        create("baseline") {
            initWith(getByName("release"))
            matchingFallbacks.add("release")
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".debug"
            isDebuggable = false
            isMinifyEnabled = false
            isShrinkResources = false
            isProfileable = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        aidl = true
        compose = true
        buildConfig = true
    }
    androidResources {
        generateLocaleConfig = true
    }
    sourceSets {
        getByName("androidTest") { assets.srcDir("$projectDir/schemas") }
        getByName("main") {
            assets.srcDir("../web-ui/build/client")
        }
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
            pickFirsts += "lib/*/libtermux.so"
            // LiteRT-LM native code is installed on demand, independently of the APK.
            excludes += "lib/*/liblitertlm_jni.so"
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    applicationVariants.all {
        outputs.all {
            this as com.android.build.gradle.internal.api.ApkVariantOutputImpl

            // 用应用显示名作为文件名前缀：plus -> FLIT，exp -> FLIT_Dev
            val displayName = when (flavorName) {
                "exp" -> "FLIT_Dev"
                else -> "FLIT"
            }
            val buildTypeSuffix = buildType.name // release / debug
            // 版本名固定；本地包文件名仍附带日期+次数，方便区分产物。
            val apkName = localBuildMetaForApkName?.let { meta ->
                val buildDate = meta.buildDate.takeLast(4) // MMdd
                val buildNumber = meta.buildNumber.toString().padStart(2, '0')
                "${displayName}_${defaultConfig.versionName}-$buildDate.$buildNumber-${buildTypeSuffix}.apk"
            } ?: "${displayName}_${defaultConfig.versionName}-${buildTypeSuffix}.apk"

            outputFileName = apkName
        }
    }
    tasks.withType<KotlinCompile>().configureEach {
        compilerOptions.optIn.add("androidx.compose.material3.ExperimentalMaterial3Api")
        compilerOptions.optIn.add("androidx.compose.material3.ExperimentalMaterial3ExpressiveApi")
        compilerOptions.optIn.add("androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi")
        compilerOptions.optIn.add("androidx.compose.animation.ExperimentalAnimationApi")
        compilerOptions.optIn.add("androidx.compose.animation.ExperimentalSharedTransitionApi")
        compilerOptions.optIn.add("androidx.compose.foundation.ExperimentalFoundationApi")
        compilerOptions.optIn.add("androidx.compose.foundation.layout.ExperimentalLayoutApi")
        compilerOptions.optIn.add("kotlin.uuid.ExperimentalUuidApi")
        compilerOptions.optIn.add("kotlin.time.ExperimentalTime")
        compilerOptions.optIn.add("kotlinx.coroutines.ExperimentalCoroutinesApi")
    }
}

tasks.register("buildAll") {
    dependsOn("assembleRelease", "bundleRelease")
    description = "Build both APK and AAB"
}

val webUiDir = rootProject.file("web-ui")
val webUiBuildDir = File(webUiDir, "build/client")

val buildWebUi by tasks.registering(Exec::class) {
    workingDir = webUiDir
    commandLine("npm", "run", "build")
    outputs.dir(webUiBuildDir)
}

tasks.named("preBuild") {
    dependsOn(buildWebUi)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(
        project.layout.projectDirectory.file("compose_compiler_config.conf")
    )
}

dependencies {
    // Must match LocalRuntimePackage.LITERT_VERSION and the downloaded AAR checksum.
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.16.1")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.documentfile)
    implementation(libs.xz)
    implementation(libs.termux.terminal.view)

    // Compose
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.a2ui.engine)
    implementation(libs.androidx.a2ui.compose)
    implementation(libs.androidx.a2ui.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.material3.adaptive)
    implementation(libs.androidx.material3.adaptive.layout)

    // Navigation 2
    implementation(libs.androidx.navigation2)

    // Navigation 3
//    implementation(libs.androidx.navigation3.runtime)
//    implementation(libs.androidx.navigation3.ui)
//    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
//    implementation(libs.androidx.material3.adaptive.navigation3)

    // Firebase
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.analytics)
    implementation(libs.firebase.crashlytics)
    implementation(libs.firebase.config)

    // DataStore
    implementation(libs.androidx.datastore.preferences)

    // Image metadata extractor
    // https://github.com/drewnoakes/metadata-extractor
    implementation(libs.metadata.extractor)

    // koin
    implementation(platform(libs.koin.bom))
    implementation(libs.koin.android)
    implementation(libs.koin.compose)
    implementation(libs.koin.androidx.workmanager)

    // jetbrains markdown parser
    implementation(libs.jetbrains.markdown)

    // okhttp
    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)
    implementation(libs.retrofit)
    implementation(libs.retrofit.serialization.json)

    // ktor client
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)

    // ktor server
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.auth)
    implementation(libs.ktor.server.compression)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.default.headers)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.jmdns)
    implementation(libs.jose4j)

    // pebble (template engine)
    implementation(libs.pebble)

    // coil
    implementation(libs.coil.compose)
    implementation(libs.coil.okhttp)
    implementation(libs.coil.svg)

    // serialization
    implementation(libs.kotlinx.serialization.json)

    // zxing
    implementation(libs.zxing.core)

    // quickie (qrcode scanner)
    implementation(libs.quickie.bundled)
    implementation(libs.barcode.scanning)
    implementation(libs.androidx.camera.core)

    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.paging)
    ksp(libs.androidx.room.compiler)

    // Paging3
    implementation(libs.androidx.paging.runtime)
    implementation(libs.androidx.paging.compose)

    // Color Picker
    implementation(libs.compose.colorpicker)

    // WebDav
    implementation(libs.dav4jvm) {
        exclude(group = "org.ogce", module = "xpp3")
    }

    // Apache Commons Text
    implementation(libs.commons.text)
    implementation(libs.diff.match.patch)

    // Local Chinese word segmentation for keyword memory retrieval
    implementation(libs.jieba.analysis)

    // Offline token estimate for the context composition bar (cl100k_base).
    implementation(libs.jtokkit)

    // Toast (Sonner)
    implementation(libs.sonner)

    // Reorderable (https://github.com/Calvin-LL/Reorderable/)
    implementation(libs.reorderable)

    // Haze (glassmorphism blur for Compose, https://github.com/chrisbanes/haze)
    implementation(libs.haze)
    implementation(libs.haze.materials)

    // lucide icons
    implementation(libs.lucide.icons)

    // image viewer
    implementation(libs.image.viewer)

    // JLatexMath
    // https://github.com/rikkahub/jlatexmath-android
    implementation(libs.jlatexmath)
    implementation(libs.jlatexmath.font.greek)
    implementation(libs.jlatexmath.font.cyrillic)

    // mcp
    implementation(libs.modelcontextprotocol.kotlin.sdk)

    // modules
    implementation(project(":ai"))
    implementation(project(":document"))
    implementation(project(":highlight"))
    implementation(project(":search"))
    implementation(project(":tts"))
    implementation(project(":mediagen"))
    implementation(project(":common"))
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.jar", "*.aar"))))
    implementation(kotlin("reflect"))

    // Glance (Widgets)
    implementation(libs.androidx.glance)
    implementation(libs.androidx.glance.material3)

    // Leak Canary
    // debugImplementation(libs.leakcanary.android)

    // tests
    testImplementation(libs.junit)
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.ui.test.junit4)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}
