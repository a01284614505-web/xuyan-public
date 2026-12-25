plugins {
    id("rikkahub.android.library")
    alias(libs.plugins.kotlin.serialization)
}
android { namespace = "me.rerere.rikkahub.s3" }
dependencies {
    implementation(libs.ktor.client.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
}
