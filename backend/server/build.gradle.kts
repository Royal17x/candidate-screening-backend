plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass.set("com.aicodescreening.server.ApplicationKt")
}

dependencies {
    implementation(project(":contracts"))
    implementation(project(":backend:domain"))
    implementation(project(":backend:application"))
    implementation(project(":backend:infrastructure"))

    implementation(libs.ktor.server.rate.limit)
    implementation(libs.coroutines.core)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.logback.classic)
    implementation(libs.ktor.server.auth)

    testImplementation(libs.ktor.server.test.host)
    testImplementation(kotlin("test-junit"))
}
