plugins {
    kotlin("jvm")
    id("java")
    id("com.gradleup.shadow")
}

// PowerNukkitX 运行时为 Java 17+。
// javac 需 JDK 25 才能读取 PNX 的 Java 25 class（version 69），--release 17 保证产物兼容 Java 17 服务器。
// javac 必须 JDK 25 才能读取 PNX 的 Java 25 class（version 69）；
// -target/-source 17 保证产物兼容 Java 17 服务器（不能用 --release，它会拒绝高版本 classpath class）。
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
tasks.compileJava {
    javaCompiler.set(javaToolchains.compilerFor { languageVersion.set(JavaLanguageVersion.of(25)) })
}
kotlin { jvmToolchain(17) }

dependencies {
    implementation("org.xerial:sqlite-jdbc:3.46.1.3")
    implementation(project(":common-Bot"))
    compileOnly(files("libs/powernukkitx.jar"))
    testImplementation(kotlin("test"))
}

tasks.shadowJar {
    archiveBaseName.set("HuHoBot-Penguin-Nukkit")
    archiveVersion.set("2.2.0")
    archiveClassifier.set("")
    // common-Bot 全量打入；PNX 运行时由服务器提供
    dependencies { exclude(dependency("org.powernukkitx:.*")) }
}
