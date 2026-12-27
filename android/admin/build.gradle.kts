plugins { id("com.android.application") }

android {
    namespace = "com.indiag.admin"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.indiag.admin"
        minSdk = 34
        targetSdk = 36
        versionCode = 1
        versionName = "0.1-proto"
    }
    testOptions {
        // Say why a test failed in the log, which is all a CI run leaves behind.
        unitTests.all { test ->
            test.testLogging {
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                events("failed")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // Android supplies org.json at run time; unit tests need a real copy.
    testImplementation("org.json:json:20240303")
}
