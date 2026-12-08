plugins {
    kotlin("jvm")
    id("java")
    id("com.gradleup.shadow")
}

// javac 需 JDK 21+ 读取 Allay 的 Java 21 class（version 65）；target 17 保证产物兼容 Java 17 服务器。
tasks.compileJava {
    javaCompiler.set(javaToolchains.compilerFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    sourceCompatibility = "17"
    targetCompatibility = "17"
}
java { toolchain { languageVersion.set(JavaLanguageVersion.of(17)) } }
kotlin { jvmToolchain(17) }

dependencies {
    implementation("org.xerial:sqlite-jdbc:3.46.1.3")
    implementation(project(":common-Bot"))
    compileOnly(files("libs/allay-server.jar"))
    testImplementation(kotlin("test"))
}

tasks.shadowJar {
    archiveBaseName.set("HuHoBot-Penguin-Allay")
    archiveVersion.set("2.2.0")
    archiveClassifier.set("")
}
