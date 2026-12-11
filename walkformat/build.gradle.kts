plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin {
    jvmToolchain(17)
}

val walkEngineSo = rootProject.layout.projectDirectory.file("app/build/walkengine/libwalkengine.so")

val hostWalkEngine = tasks.register<Exec>("hostWalkEngine") {
    commandLine("bash", rootProject.file("native/walkengine/host-build.sh").absolutePath)
}

// There are no unit tests. Every Test task succeeds when it finds none.
tasks.withType<Test>().configureEach {
    filter {
        setFailOnNoMatchingTests(false)
    }
}

tasks.named<Test>("test") {
    dependsOn(hostWalkEngine)
    environment("WALKENGINE_LIB", walkEngineSo.asFile.absolutePath)
}
