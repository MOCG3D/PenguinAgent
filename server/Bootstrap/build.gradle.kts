plugins { `java-library` }

java { toolchain { languageVersion.set(JavaLanguageVersion.of(21)) } }

tasks.jar {
    archiveBaseName.set("HuHoBot-Penguin-RuntimeDownload")
    archiveVersion.set("2.2.0")
}

dependencies {
    // 仅编译期需要 Bukkit 基础 API；运行库由宿主服务器提供
    compileOnly(files("/root/.gradle/caches/modules-2/files-2.1/org.spigotmc/spigot-api/1.16.5-R0.1-SNAPSHOT/2c2dfc5e5eade1a5e959b06b92e25ab411b5e5ea/spigot-api-1.16.5-R0.1-SNAPSHOT.jar"))
}
