plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

val walkEngineSo = rootProject.layout.projectDirectory.file("app/build/walkengine/libwalkengine.so")

val hostWalkEngine = tasks.register<Exec>("hostWalkEngine") {
    commandLine("bash", rootProject.file("native/walkengine/host-build.sh").absolutePath)
}

tasks.named<Test>("test") {
    dependsOn(hostWalkEngine)
    environment("WALKENGINE_LIB", walkEngineSo.asFile.absolutePath)
}
