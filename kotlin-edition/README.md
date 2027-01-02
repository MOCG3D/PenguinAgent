# kotlin-edition — HuHoBotPenguin 纯 Kotlin 版（独立工程）

本目录是 **Kotlin 语言实现的完整 HuHoBotPenguin**（Java 版在主仓库根目录）。
两门语言功能同步（v2.2.0），同名类互不冲突因为它们是**两个独立 Gradle 工程**。

## 与 Java 版的关系

| | Java 版（主工程） | Kotlin 版（本目录） |
|---|---|---|
| 位置 | `common/` `server/`（仓库根） | `kotlin-edition/common/` `kotlin-edition/server/` |
| 构建 | `./gradlew build` | `./gradlew -p kotlin-edition build` |
| 产物 | `server/Spigot/build/libs/HuHoBot-Penguin-2.2.0.jar` | `kotlin-edition/server/Spigot/build/libs/HuHoBot-Penguin-2.2.0.jar` |
| Release 资产 | `*-2.2.0-java.jar` | `*-2.2.0-KT.jar` |

两边共享 `../deps/qqpd-bot-java`（QQ 官方 SDK 子模块），无需复制。

## 构建

```bash
# 在仓库根目录执行（共用根 gradlew）
./gradlew -p kotlin-edition build -x test

# 只构建 Spigot 端
./gradlew -p kotlin-edition :server-Spigot:build -x test
```

要求：JDK 21（编译）；产物与 Java 版同版本号 2.2.0。

## 同步约定

- 新功能必须 **Java 与 Kotlin 双端同步**（功能、命令、提示文案一致）
- Java 端改动：`common/Bot/src/main/java/...`
- Kotlin 端改动：`kotlin-edition/common/Bot/src/main/kotlin/...`
- 两端断言测试基准一致（见 Release 说明与 ALL.md）
