import groovy.json.JsonSlurper
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose)
}

// Upload-key signing comes from an untracked keystore.properties (see keystore.properties.example)
// or from environment variables in CI. Without either, release builds are produced unsigned.
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}

fun signingValue(property: String, environment: String): String? =
    keystoreProperties.getProperty(property) ?: System.getenv(environment)

android {
    namespace = "io.github.jonassjoh.kronaby.android"
    // The current androidx libraries need the API 37.1 definitions to compile; the app still targets 36.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "io.github.jonassjoh.kronaby"
        minSdk = 26
        targetSdk = 36
        versionCode = 18
        versionName = "0.13.0"
    }

    signingConfigs {
        create("release") {
            signingValue("storeFile", "UPLOAD_STORE_FILE")?.let { path ->
                storeFile = rootProject.file(path)
                storePassword = signingValue("storePassword", "UPLOAD_STORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "UPLOAD_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "UPLOAD_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // Lets a development build sit next to the Play version on the same phone.
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    // Lists the app's languages in Android 13+ "App languages"; the default locale is in res/resources.properties.
    androidResources {
        generateLocaleConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            output.outputFileName.set(
                output.versionName.map { version ->
                    "kronaby-unofficial-$version-${variant.name}.apk"
                },
            )
        }
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.lifecycle.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.coroutines.test)
}

fun runtimeNoticeArtifacts(configurationName: String) =
    configurations.getByName(configurationName).incoming.artifactView {
        componentFilter { it is ModuleComponentIdentifier }
    }.artifacts.artifacts

val noticeDirectory = layout.projectDirectory.dir("src/main/assets/notices")

tasks.register("writeThirdPartyInventory") {
    group = "documentation"
    description = "Write resolved external runtime coordinates and local artifact paths for notice maintenance"
    doLast {
        val destination = layout.buildDirectory.file("notices/runtime.tsv").get().asFile
        destination.parentFile.mkdirs()
        destination.writeText(
            runtimeNoticeArtifacts("debugRuntimeClasspath")
                .map { "${it.id.componentIdentifier.displayName}\t${it.file.absolutePath}" }
                .distinct().sorted().joinToString("\n", postfix = "\n"),
        )
    }
}

val verifyThirdPartyNotices by tasks.registering {
    group = "verification"
    description = "Check offline notices against debug/release runtime dependencies and bundled fonts"
    inputs.dir(noticeDirectory)
    inputs.dir(layout.projectDirectory.dir("src/main/res/font"))
    doLast {
        val directory = noticeDirectory.asFile
        val inventory = JsonSlurper().parse(directory.resolve("inventory.json")) as Map<*, *>
        check(inventory["schema"] == 1) { "Unknown notice inventory schema" }
        fun records(key: String) = (inventory[key] as List<*>).map { it as Map<*, *> }
        fun sha256(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it) }

        val components = records("components")
        val recorded = components.map { it["coordinate"] as String }.toSet()
        check(recorded.size == components.size) { "Duplicate runtime notice entries" }
        for (variant in listOf("debug", "release")) {
            val resolved = runtimeNoticeArtifacts("${variant}RuntimeClasspath")
                .map { it.id.componentIdentifier.displayName }.toSet()
            check(resolved == recorded) {
                "Update third-party notices for $variant. Missing: ${resolved - recorded}; stale: ${recorded - resolved}"
            }
        }
        val documents = records("documents")
        val documentNames = documents.map { it["file"] as String }.toSet()
        check(documentNames.size == documents.size) { "Duplicate notice documents" }
        check(directory.listFiles().orEmpty().filter { it.extension == "txt" }.map { it.name }.toSet() == documentNames)
        documents.forEach { document ->
            val name = document["file"] as String
            check(Regex("[a-z-]+\\.txt").matches(name)) { "Invalid notice filename" }
            val file = directory.resolve(name)
            check(file.length() > 500 && sha256(file) == document["sha256"]) { "Notice changed: $name" }
        }
        val fonts = records("fonts")
        val fontDirectory = layout.projectDirectory.dir("src/main/res/font").asFile
        check(fontDirectory.listFiles().orEmpty().map { it.name }.toSet() == fonts.map { it["file"] }.toSet()) {
            "Update the font notice inventory"
        }
        fonts.forEach { font ->
            val file = fontDirectory.resolve(font["file"] as String)
            check(sha256(file) == font["sha256"]) { "Font changed: ${file.name}" }
        }
        check((components + fonts).all { it["notice"] in documentNames }) { "Missing component notice" }
    }
}

tasks.matching { it.name == "preBuild" || it.name == "check" }.configureEach {
    dependsOn(verifyThirdPartyNotices)
}
