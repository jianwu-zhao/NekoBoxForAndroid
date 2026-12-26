#!/bin/bash
# Prepare script for Actions Gradle build
set -e

# Gradle 8.10.2 / AGP 8.8.1 需要 JDK 17；JDK 选择逻辑已下移到 gradlew（按版本检测），
# 这里不再改写 gradle.properties。
export JAVA_HOME="${JAVA_HOME:-}"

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
