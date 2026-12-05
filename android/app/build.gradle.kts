plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Číslo sestavení dodává GitHub Actions; ručně 1.
val ciVersion = (System.getenv("VERSION_CODE") ?: "1").toInt()
// Podpisový klíč: GitHub Actions ho vytvoří z tajného úložiště (secrets) do android/keystore/.
// Ve veřejném repozitáři klíč NENÍ. Bez něj se APK podepíše ladicím klíčem (jen pro zkoušku).
val ks = rootProject.file("keystore/meridian.jks")
val ksPass = System.getenv("MERIDIAN_KS_PASS") ?: ""
// API klíč Mapy.com: GitHub Actions ho předá z tajného údaje MAPY_API_KEY (repo je veřejné, v kódu klíč NENÍ).
// Bez něj aplikace kreslí mapu z CARTO. Povolené jsou jen znaky klíče, aby nešlo nic podstrčit do kódu.
val mapyKey = (System.getenv("MAPY_API_KEY") ?: "").trim().filter { it.isLetterOrDigit() || it == '-' || it == '_' }

// Webová část Meridianu (index.html, dtc-cs.js, assets…) se bere z kořene repozitáře
// a při sestavení se zkopíruje do APK. Aplikace tak běží celá offline.
val webDir = layout.buildDirectory.dir("web")
val copyWeb by tasks.registering(Sync::class) {
    from(rootProject.projectDir.parentFile) {
        include("index.html", "dtc-cs.js", "version.json", "manifest.webmanifest", "CHANGELOG.md")
        include("assets/**", "fonts/**", "icons/**")
    }
    into(webDir.map { it.dir("web") })
}

android {
    namespace = "cz.kuba.meridian"
    compileSdk = 35

    defaultConfig {
        applicationId = "cz.kuba.meridian"
        minSdk = 29
        targetSdk = 34
        versionCode = ciVersion
        versionName = "4.1.0"
        System.getenv("VERSION_NAME")?.takeIf { it.isNotBlank() }?.let { versionName = it }
        buildConfigField("String", "MAPY_KEY", "\"$mapyKey\"")
    }

    signingConfigs {
        if (ks.exists() && ksPass.isNotEmpty()) {
            create("meridian") {
                storeFile = ks
                storePassword = ksPass
                keyAlias = "meridian"
                keyPassword = ksPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (ks.exists() && ksPass.isNotEmpty()) signingConfigs.getByName("meridian")
                            else signingConfigs.getByName("debug")
        }
    }

    sourceSets["main"].assets.srcDir(webDir)

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    lint { abortOnError = false }
}

tasks.named("preBuild") { dependsOn(copyWeb) }

dependencies {
    implementation("androidx.webkit:webkit:1.12.1")
}
