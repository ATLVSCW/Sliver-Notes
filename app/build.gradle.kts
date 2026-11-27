plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.protobuf)
}

android {
    namespace = "com.atlvscw.slivernotes"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.atlvscw.slivernotes"
        minSdk = 35
        targetSdk = 37
        versionCode = 1
        // The GitHub build number, shown in the crash catcher's text (CrashLog.kt). versionCode
        // stays 1 so any build installs over any other.
        versionName = "build " + (System.getenv("GITHUB_RUN_NUMBER") ?: "local")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    packaging {
        resources {
            // The PDF library's helper libraries each carry a copy of these files.
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            excludes += "META-INF/DEPENDENCIES"
            excludes += "META-INF/LICENSE*"
            excludes += "META-INF/NOTICE*"
        }
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.protobuf.javalite)
    implementation(libs.protobuf.kotlin.lite)
    // Front buffered rendering for the live stroke (Appendix B section 9, issue #8).
    implementation(libs.androidx.graphics.core)
    // PDF export (item 61): unmarked imported PDF pages are copied into the exported PDF
    // unchanged, which needs a PDF library. Offline; Apache 2.0.
    implementation(libs.pdfbox.android)
}

// The page format (master Appendix B section 5). Classes are generated from
// src/main/proto/sliver/page/v1/page.proto.
protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:${libs.versions.protobuf.get()}"
    }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins {
                create("java") { option("lite") }
                create("kotlin") { option("lite") }
            }
        }
    }
}
