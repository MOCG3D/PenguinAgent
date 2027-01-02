#!/bin/bash
# Forge 多版本构建矩阵：1.20.1 ~ 1.21.8（反射方案，单源码跨版本）
# 用法: ./build-matrix.sh
# 每版本: 从 maven.minecraftforge.net 拉三件套 + universal，javac 编译验证，合并运行时
set -e
cd "$(dirname "$0")"
JAVA=${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-arm64}
export PATH=$JAVA/bin:$PATH
MV=https://maven.minecraftforge.net/net/minecraftforge

# mc:forge 三元组（ Forge 47=1.20.1 49=1.20.4 52=1.21.1 54=1.21.4 58=1.21.8 ）
ALL="1.20.1:47.4.29
1.20.4:49.2.13
1.21.1:52.1.21
1.21.4:54.1.22
1.21.8:58.1.26"
LIST=${1:-$ALL}
COMMON_JAR=${COMMON_JAR_OVERRIDE:-../../common/Bot/build/libs/common-Bot-2.2.0.jar}
SHADOW_JAR=${SHADOW_JAR_OVERRIDE:-../../server/Spigot/build/libs/HuHoBot-Penguin-2.2.0.jar}
OUT_SUFFIX=${OUT_SUFFIX:-}

mkdir -p build/matrix libs deps
for ENTRY in $LIST; do
  MC=$(echo $ENTRY | cut -d: -f1)
  FV=$(echo $ENTRY | cut -d: -f2)
  D="deps/$FV"
  mkdir -p "$D"
  echo "════ Forge $MC ($FV) ════"
  # universal 必需；eventbus/fmlcore/javafmllanguage 版本号随 forge 变，按已有缓存或 metadata 探测
  [ -f "$D/forge-universal.jar" ] || curl -sL --max-time 120 -o "$D/forge-universal.jar" "$MV/forge/$MC-$FV/forge-$MC-$FV-universal.jar"
  for A in javafmllanguage fmlcore; do
    VV="$MC-$FV"
    [ -f "$D/$A.jar" ] || curl -sL --max-time 60 -o "$D/$A.jar" "$MV/$A/$VV/$A-$VV.jar" || true
  done
  # eventbus：Forge 47~54 用 6.2.33（api.SubscribeEvent）；58 用 7.0.7（listener.SubscribeEvent）
  if [[ "$FV" == 58.* ]]; then EB_V=7.0.7; else EB_V=6.2.33; fi
  if ! head -c2 "$D/eventbus.jar" 2>/dev/null | grep -q PK; then
    rm -f "$D/eventbus.jar"
    curl -sL --max-time 90 -o "$D/eventbus.jar" "$MV/eventbus/$EB_V/eventbus-$EB_V.jar"
  fi
  # 编译期依赖：kotlin-stdlib + slf4j（优先从 gradle 缓存复制）
  if [ ! -f "$D/kotlin-stdlib.jar" ]; then
    KSL=$(ls /root/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/*/*/kotlin-stdlib-*.jar 2>/dev/null | grep -v sources | head -1)
    [ -n "$KSL" ] && cp "$KSL" "$D/kotlin-stdlib.jar"
  fi
  if [ ! -f "$D/slf4j-api.jar" ]; then
    SLF=$(ls /root/.gradle/caches/modules-2/files-2.1/org.slf4j/slf4j-api/*/*/slf4j-api-*.jar 2>/dev/null | grep -v sources | head -1)
    [ -n "$SLF" ] && cp "$SLF" "$D/slf4j-api.jar"
  fi
  head -c2 "$D/forge-universal.jar" | grep -q PK || { echo "$MC universal 下载失败"; continue; }
  head -c2 "$D/eventbus.jar" 2>/dev/null | grep -q PK || EB_JAR=""
  head -c2 "$D/javafmllanguage.jar" 2>/dev/null | grep -q PK || JF_JAR=""
  # 编译验证（反射方案只需 forge 类 + 注解）
  rm -rf build/matrix-classes && mkdir -p build/matrix-classes
  # eventbus 7.x（Forge 58+/1.21.8+）：SubscribeEvent 移到 listener 子包
  SRC_DIR=src/main/java
  if [[ "$FV" == 58.* ]]; then
    rm -rf build/src-58 && cp -r src/main/java build/src-58
    find build/src-58 -name '*.java' -exec sed -i 's|import net.minecraftforge.eventbus.api.SubscribeEvent;|import net.minecraftforge.eventbus.api.listener.SubscribeEvent;|' {} +
    SRC_DIR=build/src-58
  fi
  CP="$D/forge-universal.jar:$D/eventbus.jar:$D/fmlcore.jar:$D/javafmllanguage.jar:$D/kotlin-stdlib.jar:$D/slf4j-api.jar:$COMMON_JAR"
  if $JAVA/bin/javac --release 17 -cp "$CP" -d build/matrix-classes $(find $SRC_DIR -name '*.java') 2>build/matrix-err.txt; then
    # 合并运行时
    python3 - "$COMMON_JAR" ""$SHADOW_JAR"" "build/matrix/HuHoBot-Penguin-Forge-$MC-1.0.0$OUT_SUFFIX.jar" "$D" <<'PY'
import sys, zipfile
common, shadow, out, dep_dir = sys.argv[1:5]
EXCLUDE = ("org/bukkit", "io/papermc", "agent/spigot", "dev/roune", "net/kyori", "org/bstats",
           "net/minecraftforge", "net/minecraft", "com/google/gson", "org/slf4j")
merged = {}
with zipfile.ZipFile(common) as z:
    for n in z.namelist():
        if not n.endswith("/"): merged[n] = z.read(n)
with zipfile.ZipFile(shadow) as z:
    for n in z.namelist():
        if n in merged or n.endswith("/"): continue
        if n.startswith(EXCLUDE): continue
        if n.startswith("META-INF/") and (n.endswith((".SF",".DSA")) or "signatures" in n): continue
        merged[n] = z.read(n)
# mod 自己的类（含 mods.toml）
import os
mod_src = "build/matrix-classes"
for root, _, files in os.walk(mod_src):
    for f in files:
        p = os.path.join(root, f)
        n = os.path.relpath(p, mod_src)
        merged[n] = open(p, "rb").read()
for f in os.listdir("src/main/resources/META-INF"):
    merged["META-INF/" + f] = open("src/main/resources/META-INF/" + f, "rb").read()
merged["config.yml"] = open("src/main/resources/config.yml", "rb").read()
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for n, d in merged.items(): z.writestr(n, d)
print("合并完成:", out)
PY
  else
    echo "$MC 编译失败:"; head -5 build/matrix-err.txt
  fi
done
ls -la build/matrix/ 2>/dev/null
