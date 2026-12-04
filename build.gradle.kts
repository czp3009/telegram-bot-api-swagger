plugins {
    alias(libs.plugins.kotlinJvm) apply false
}

group = "com.hiczp"
version = "0.0.1"

subprojects {
    group = rootProject.group
    version = rootProject.version
}
