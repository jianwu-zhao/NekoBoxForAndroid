#!/bin/bash
# Prepare script for Actions Gradle build
set -e

# 工作流没有 setup-java 时，runner 默认 JDK 可能是 25，Gradle 8.10.2/AGP 8.8.1 不支持。
# 优先用 runner 自带的 JDK 17，并把 org.gradle.java.home 写进 gradle.properties（子进程 export 不传给后续 ./gradlew）
JDK17="${JAVA_HOME_17_X64:-}"
if [ -z "$JDK17" ]; then
    for d in /usr/lib/jvm/*17* /usr/lib/jvm/*temurin-17* /opt/hostedtoolcache/Java_Temurin-Hotspot_jdk/17*; do
        if [ -x "$d/bin/java" ]; then JDK17="$d"; break; fi
    done
fi
if [ -n "$JDK17" ] && [ -x "$JDK17/bin/java" ]; then
    echo "Using JDK17: $JDK17"
    if ! grep -q '^org.gradle.java.home=' gradle.properties 2>/dev/null; then
        echo "org.gradle.java.home=$JDK17" >> gradle.properties
    fi
fi

#### Download assets
bash buildScript/lib/assets.sh

exit

#### Download "external" from Internet
#rm -rf external
#mkdir -p external
#cd external
#
#echo "Downloading preferencex-android"
#wget -q -O tmp.zip https://github.com/SagerNet/preferencex-android/archive/8bdb0c6ae44f378b073c6a1c850d03d729b70ff8.zip
#unzip tmp.zip > /dev/null 2>&1
#mv preferencex-android-* preferencex
#
#rm tmp.zip
