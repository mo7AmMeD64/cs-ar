import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

version = 1

cloudstream {
    description = "Bee — أنمي ياباني مترجم، مع ترجمة عربية عند توفرها"
    authors = listOf("mo7AmMeD64")
    language = "ar"
    status = 1
    tvTypes = listOf("Anime")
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
