import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

version = 2

cloudstream {
    description = "Bikiniflix — أفلام ومسلسلات مع ترجمة عربية عند توفرها"
    authors = listOf("mo7AmMeD64")
    language = "ar"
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
