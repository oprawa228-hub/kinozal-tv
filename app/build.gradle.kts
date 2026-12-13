import com.android.build.api.instrumentation.*
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

plugins {
    alias(libs.plugins.android)
    alias(libs.plugins.kotlin)
    alias(libs.plugins.compose)
}

// NewPipeExtractor 0.27.1 calls java.net overloads introduced on Android 13.
// Use the same charset's name, supported since API 1. Both invocation stacks
// have identical depth. Only these two methods in this exact dependency class change.
abstract class LegacyUrlCodec : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) =
        classData.className == "org.schabi.newpipe.extractor.utils.Utils"

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?,
                                     exceptions: Array<out String>?): MethodVisitor {
                val next = super.visitMethod(access, name, descriptor, signature, exceptions)
                return object : MethodVisitor(Opcodes.ASM9, next) {
                    override fun visitMethodInsn(opcode: Int, owner: String, name: String,
                                                 descriptor: String, isInterface: Boolean) {
                        if (opcode == Opcodes.INVOKESTATIC &&
                            descriptor == "(Ljava/lang/String;Ljava/nio/charset/Charset;)Ljava/lang/String;" &&
                            ((owner == "java/net/URLDecoder" && name == "decode") ||
                             (owner == "java/net/URLEncoder" && name == "encode"))) {
                            super.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/nio/charset/Charset",
                                "name", "()Ljava/lang/String;", false)
                            super.visitMethodInsn(opcode, owner, name,
                                "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", false)
                        } else super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
                    }
                }
            }
        }
}

androidComponents.onVariants { variant ->
    variant.instrumentation.transformClassesWith(LegacyUrlCodec::class.java, InstrumentationScope.ALL) {}
}

// Rebuild the isolated TV authorization module from the exact npm lockfile.
val authFolder = rootProject.file("auth")
val authAsset = layout.buildDirectory.dir("generated/login")
val authPackages = tasks.register<Exec>("installAuthDependencies") {
    workingDir(authFolder)
    inputs.files(authFolder.resolve("package.json"), authFolder.resolve("package-lock.json"))
    outputs.file(authFolder.resolve("node_modules/youtubei.js/dist/src/core/OAuth2.js"))
    commandLine(if (System.getProperty("os.name").startsWith("Windows")) "npm.cmd" else "npm",
        "ci","--ignore-scripts","--no-audit","--no-fund")
}
val authBundle = tasks.register<Exec>("bundleTvLogin") {
    dependsOn(authPackages)
    workingDir(authFolder)
    inputs.files(authFolder.resolve("bundle.mjs"),authFolder.resolve("tv.js"),authFolder.resolve("package-lock.json"))
    outputs.file(authAsset.map { it.file("tv-login.js") })
    commandLine("node","bundle.mjs",authAsset.get().file("tv-login.js").asFile.absolutePath)
}
tasks.named("preBuild").configure { dependsOn(authBundle) }

android {
    sourceSets.named("main") { assets.srcDir(authAsset) }
    namespace = "ru.oprawa.kinozal"
    compileSdk = 36

    defaultConfig {
        applicationId = "ru.oprawa.kinozal"
        minSdk = 26
        targetSdk = 36
        testInstrumentationRunner = "ru.oprawa.kinozal.VoiceInstrument"
        versionCode = 24
        buildConfigField("boolean", "LOCAL_SAMPLES", "false")
        versionName = "0.4.0-preview.17"
    }
    val localKey = rootProject.file(".local/kinozal-debug.keystore")
    if (localKey.exists()) signingConfigs.getByName("debug") { storeFile = localKey }
    buildTypes {
        debug {
            buildConfigField("boolean", "LOCAL_SAMPLES", file("src/debug/res/raw/iceland.mp4").exists().toString())
        }
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (providers.gradleProperty("localPreview").orNull == "true") {
                check(localKey.exists()) { "Local preview signing identity missing" }
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }
    packaging.resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/INDEX.LIST", "META-INF/versions/*/module-info.class")
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.compose.foundation:foundation:1.11.4")
    implementation("androidx.tv:tv-material:1.1.0")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("com.google.zxing:core:3.5.3")
    implementation("io.github.dokar3:quickjs-kt:1.0.2")
    implementation(libs.player.core)
    implementation(libs.hls)
    implementation(libs.player.ui)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
