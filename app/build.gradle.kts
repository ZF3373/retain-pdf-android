plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Only the browser distribution is needed at runtime. Bundle it for offline use.
val katexVersion = "0.16.47"
val katex by configurations.creating { isTransitive = false }
val mathAssets = layout.buildDirectory.dir("generated/mathAssets")
val extractKatex by tasks.registering(Sync::class) {
    from(zipTree(katex.elements.map { it.single() })) {
        val root = "META-INF/resources/webjars/katex/$katexVersion/"
        include("${root}LICENSE", "${root}dist/katex.min.js", "${root}dist/katex.min.css", "${root}dist/fonts/*.woff2")
        eachFile { path = "math/" + path.removePrefix(root).removePrefix("dist/") }
        includeEmptyDirs = false
    }
    into(mathAssets)
}

android {
    namespace = "com.retainpdf.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.retainpdf.android"
        minSdk = 26
        targetSdk = 35
        versionCode = 23
        versionName = "0.5.8"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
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
    }
    sourceSets["main"].assets.srcDir(mathAssets)
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

tasks.named("preBuild") { dependsOn(extractKatex) }

dependencies {
    katex("org.webjars.npm:katex:$katexVersion")
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material3:material3-window-size-class")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.xerial:sqlite-jdbc:3.46.1.3")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}

// 测试 JVM 独立于 Gradle。对照工具切换或刚构建好时，不能复用之前跳过的测试结果。
val interopExe = providers.systemProperty("retainpdf.interopExe")
    .orElse(providers.environmentVariable("RETAINPDF_INTEROP_EXE"))
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    interopExe.orNull?.let { systemProperty("retainpdf.interopExe", rootProject.file(it).absolutePath) }
    inputs.files(
        rootProject.fileTree("tools/interop-check/target/debug") {
            include("interop-check", "interop-check.exe")
        },
        interopExe.orNull?.let { rootProject.file(it) },
    ).withPropertyName("interopTool")
}

tasks.register("printTestClasspath") {
    doLast {
        val testTask = tasks.named("testDebugUnitTest").get() as org.gradle.api.tasks.testing.Test
        println("CLASSPATH_START")
        println(testTask.classpath.asPath)
        println("CLASSPATH_END")
    }
}
