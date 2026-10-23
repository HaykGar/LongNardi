import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Repo root: models, art and fixtures are shared with iOS (../shared).
val repoRoot: File = rootProject.projectDir.parentFile
val sharedDir = File(repoRoot, "shared")

// The app version comes from the one shared version file (also read by iOS).
// Plain `KEY = value` lines; `//` lines are comments.
val sharedVersions: Map<String, String> = File(sharedDir, "version.xcconfig").readLines()
    .map { it.trim() }
    .filter { it.isNotEmpty() && !it.startsWith("//") }
    .mapNotNull { Regex("""^(\w+)\s*=\s*(.+)$""").find(it)?.destructured }
    .associate { (k, v) -> k to v.trim() }

// Supabase credentials for cloud upload, from the gitignored android/supabase.properties
// (copy supabase.example.properties). Without them the app builds, queues finished
// games and never sends; the build itself never contacts Supabase.
val supabase = Properties().apply {
    rootProject.file("supabase.properties").takeIf { it.isFile }?.reader()?.use { load(it) }
}
/** A Java string literal for BuildConfig (empty when the key is missing). */
fun supabaseField(key: String): String =
    "\"" + supabase.getProperty(key, "").trim().replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.haykg.nardi"
    compileSdk = 36
    ndkVersion = "27.3.13750724"

    defaultConfig {
        applicationId = "com.haykg.nardi"
        minSdk = 26
        targetSdk = 36
        // Android build number (per platform, like iOS CURRENT_PROJECT_VERSION): `nardi.versionCode`
        // in gradle.properties, bumped before each Play upload; CI / a release build may pass
        // -Pnardi.versionCode=N instead. It is the `build` value of every uploaded game.
        versionCode = providers.gradleProperty("nardi.versionCode").get().toInt()
        versionName = sharedVersions.getValue("NARDI_APP_VERSION")
        buildConfigField("String", "ENGINE_VERSION", "\"${sharedVersions.getValue("NARDI_ENGINE_VERSION")}\"")
        buildConfigField("String", "SUPABASE_URL", supabaseField("supabase.url"))
        buildConfigField("String", "SUPABASE_ANON_KEY", supabaseField("supabase.anonKey"))
        // true only once supabase/migrations/20261022000000_games_platform.sql is applied (iOS SUPABASE_SEND_PLATFORM).
        buildConfigField("boolean", "SUPABASE_SEND_PLATFORM", (supabase.getProperty("supabase.sendPlatform", "").trim() == "true").toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        getByName("test").java.srcDir("src/sharedTest/java")
        getByName("androidTest").java.srcDir("src/sharedTest/java")
        getByName("androidTest").assets.srcDir(File(sharedDir, "fixtures"))
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.kotlinx.serialization.json)

    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.kotlinx.serialization.json)
}

// The bots' value networks (.nardiw) and the tutorial content, shared with iOS,
// packaged as assets/models/ and assets/tutorial/.
// A generated asset dir (registered per variant, so AGP wires the task dependency)
// because a plain srcDir can't add the models/ path prefix.
abstract class SharedModelsTask : DefaultTask() {
    @get:InputDirectory
    abstract val modelsDir: DirectoryProperty

    @get:InputFile
    abstract val tutorialFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        val models = File(out, "models").apply { mkdirs() }
        modelsDir.get().asFile.listFiles { f -> f.name.endsWith(".nardiw") }!!.forEach {
            it.copyTo(File(models, it.name), overwrite = true)
        }
        tutorialFile.get().asFile.copyTo(File(out, "tutorial/tutorial.json"), overwrite = true)
    }
}

val sharedModels = tasks.register<SharedModelsTask>("sharedModels") {
    modelsDir.set(File(sharedDir, "models"))
    tutorialFile.set(File(sharedDir, "tutorial/tutorial.json"))
    outputDir.set(layout.buildDirectory.dir("generated/shared-assets"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(sharedModels, SharedModelsTask::outputDir)
    }
}

// --- Host build of libnardi for the JVM JNI smoke test ---------------------------
// Same CMakeLists as the NDK build, compiled for the build machine so the JNI
// mirror runs in plain JVM unit tests (no emulator needed, also on CI).
val hostEngineDir = layout.buildDirectory.dir("host-engine")
val cmakeExe: String = providers.environmentVariable("CMAKE").orNull
    ?: providers.environmentVariable("ANDROID_HOME").orNull
        ?.let { File(it, "cmake/3.22.1/bin/cmake") }?.takeIf { it.exists() }?.path
    ?: "cmake"

val configureHostEngine by tasks.registering(Exec::class) {
    val src = file("src/main/cpp")
    inputs.file(File(src, "CMakeLists.txt"))
    inputs.file(File(sharedDir, "version.xcconfig")).withPropertyName("versions")
    outputs.file(hostEngineDir.map { it.file("CMakeCache.txt") })
    commandLine(cmakeExe, "-S", src.path, "-B", hostEngineDir.get().asFile.path, "-DCMAKE_BUILD_TYPE=Release")
}

val buildHostEngine by tasks.registering(Exec::class) {
    dependsOn(configureHostEngine)
    inputs.dir("src/main/cpp")
    inputs.files(
        fileTree(File(repoRoot, "DecisionEngine")) { include("*.cpp", "*.h") },
        fileTree(File(repoRoot, "CoreEngine")) { include("*.cpp", "*.h") },
        File(sharedDir, "version.xcconfig"),
    ).withPropertyName("engineSources")
    outputs.dir(hostEngineDir)
    commandLine(cmakeExe, "--build", hostEngineDir.get().asFile.path, "--parallel")
}

tasks.withType<Test>().configureEach {
    dependsOn(buildHostEngine)
    val libName = System.mapLibraryName("nardi")
    systemProperty("nardi.hostLib", hostEngineDir.get().file(libName).asFile.path)
    systemProperty("nardi.fixtures", File(sharedDir, "fixtures").path)
    systemProperty("nardi.models", File(sharedDir, "models").path)
    systemProperty("nardi.tutorial", File(sharedDir, "tutorial/tutorial.json").path)
    systemProperty("nardi.engineVersion", sharedVersions.getValue("NARDI_ENGINE_VERSION"))
    // Fixtures and the host lib are read at test time, so they are task inputs too
    // (otherwise an edited fixture leaves the test task UP-TO-DATE).
    inputs.dir(File(sharedDir, "fixtures")).withPropertyName("fixtures")
    inputs.file(File(sharedDir, "tutorial/tutorial.json")).withPropertyName("tutorial")
    inputs.dir(hostEngineDir).withPropertyName("hostEngine")
}
