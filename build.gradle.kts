plugins {
    kotlin("jvm") version "2.0.21"
    application
}

group = "com.chessblitz"
version = "0.1.0"

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":chess-domain"))
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.17.2")
    implementation("com.h2database:h2:2.3.232")
    implementation("org.postgresql:postgresql:42.7.8")

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
}

application {
    mainClass.set("com.chessblitz.MainKt")
}

tasks.test {
    useJUnitPlatform()
}

tasks.register<JavaExec>("buildPuzzleDatabase") {
    group = "application"
    description = "Populate the configured puzzle database without launching the desktop app."
    dependsOn(tasks.named("classes"))
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.chessblitz.BuildPuzzleDatabaseKt")
    systemProperty("java.awt.headless", "true")
}
