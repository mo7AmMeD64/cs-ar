import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

version = 56

cloudstream {
    description = "MovieBox — أفلام ومسلسلات مع خيار Family Watch"
    authors = listOf("mo7AmMeD64")
    language = "hi"
    status = 1
    tvTypes = listOf("Movie", "TvSeries")
}

android {
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    tasks.withType<KotlinJvmCompile> {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
    }
}
