import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

val hermesMinSdk = 24

android {
    namespace = "com.naaammme.bbspace.infra.hermes"
    compileSdk = 36
    ndkVersion = "28.1.13356709"

    defaultConfig {
        minSdk = hermesMinSdk
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    sourceSets.named("main") {
        kotlin.srcDir("native/crates/hermes-android/kotlin")
    }
}

@DisableCachingByDefault(because = "Cargo caches incremental build outputs and uses the local Rust toolchain")
abstract class BuildHermes @Inject constructor(private val execOperations: ExecOperations) : DefaultTask() {
    @get:Internal
    abstract val workspace: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val rustSources: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val ndkProperties: RegularFileProperty

    @get:Input
    abstract val abis: ListProperty<String>

    @get:Input
    abstract val androidApi: Property<Int>

    @get:Input
    abstract val releaseBuild: Property<Boolean>

    @get:LocalState
    abstract val cargoTarget: DirectoryProperty

    @get:OutputDirectory
    abstract val jniLibs: DirectoryProperty

    @TaskAction
    fun build() {
        execOperations.exec {
            workingDir(workspace.get().asFile)
            environment("ANDROID_NDK_HOME", ndkProperties.get().asFile.parentFile.absolutePath)
            environment("CARGO_TARGET_DIR", cargoTarget.get().asFile.absolutePath)
            commandLine(
                listOf("cargo", "ndk") + abis.get().flatMap { listOf("-t", it) } + listOf(
                    "-P", androidApi.get().toString(), "-o", jniLibs.get().asFile.absolutePath,
                    "build", "-p", "hermes-android", "--locked",
                ) + if (releaseBuild.get()) listOf("--release") else emptyList()
            )
        }
    }
}

androidComponents {
    val includeEmulatorAbi = providers.gradleProperty("includeEmulatorAbi").map { it == "true" }.orElse(false)
    val hermesDebug = providers.gradleProperty("hermesDebug").map { it == "true" }.orElse(false)
    val ndkPropertiesFile = sdkComponents.ndkDirectory.map { it.file("source.properties") }
    val buildHermes = tasks.register<BuildHermes>("buildHermes") {
        workspace.set(layout.projectDirectory.dir("native"))
        rustSources.from(fileTree("native") {
            include("Cargo.toml", "Cargo.lock", "crates/**")
            exclude("**/kotlin/**")
        })
        ndkProperties.set(ndkPropertiesFile)
        abis.set(includeEmulatorAbi.map { emulator ->
            listOf("arm64-v8a", "armeabi-v7a") + if (emulator) listOf("x86_64") else emptyList()
        })
        androidApi.set(hermesMinSdk)
        releaseBuild.set(hermesDebug.map { !it })
        cargoTarget.set(layout.buildDirectory.dir("cargo"))
        jniLibs.set(layout.buildDirectory.dir(includeEmulatorAbi.zip(hermesDebug) { emulator, debug ->
            val abiDir = if (emulator) "with-emulator" else "device"
            val profileDir = if (debug) "debug" else "release"
            "generated/hermes/$abiDir-$profileDir"
        }))
    }
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildHermes, BuildHermes::jniLibs)
    }
}
