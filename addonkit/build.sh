#!/bin/bash
# HuHoBot-AddonKit 构建脚本（离线，零 Maven 依赖解析）
# 产物: target/HuHoBot-AddonKit.jar（已内嵌 Rhino 运行时）
set -e
cd "$(dirname "$0")"

PAPER_JAR=$(find /root/.m2/repository/io/papermc/paper/paper-api -name "paper-api-1.20.6*.jar" ! -name "*sources*" | sort | tail -1)
BUNGEE=$(find /root/.m2/repository/net/md-5 -name "bungeecord-chat*.jar" ! -name "*sources*" 2>/dev/null | tr "\n" ":")
KYORI=$(find /root/.m2/repository/net/kyori -name "*.jar" ! -name "*sources*" ! -path "*4.13.1*" ! -path "*5.2.0*" 2>/dev/null | tr "\n" ":")
RHINO_JAR=$(find /root/.m2/repository/org/mozilla/rhino-runtime -name "rhino-runtime-*.jar" | sort | tail -1)
if [ -z "$PAPER_JAR" ] || [ -z "$RHINO_JAR" ]; then
    echo "缺少依赖 jar（paper-api / rhino-runtime）"; exit 1
fi
echo "paper-api = $PAPER_JAR"
echo "rhino     = $RHINO_JAR"

rm -rf target/classes target/HuHoBot-AddonKit.jar
mkdir -p target/classes
JAVAC="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-arm64}/bin/javac"
"$JAVAC" --release 17 -encoding UTF-8 \
    -cp "$PAPER_JAR:$RHINO_JAR:$KYORI:$BUNGEE" \
    -d target/classes \
    $(find src/main/java -name "*.java")
# 内嵌 Rhino + 资源
cd target/classes
jar xf "$RHINO_JAR"
cd - > /dev/null
cp -r src/main/resources/* target/classes/
jar cf target/HuHoBot-AddonKit.jar -C target/classes .
echo "构建完成: target/HuHoBot-AddonKit.jar ($(stat -c %s target/HuHoBot-AddonKit.jar) 字节)"
