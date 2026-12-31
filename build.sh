#!/bin/bash
set -e

PROJECT="/home/user/Doubao/chats/38461646888581122/点按朗读"
BT="/home/user/android-sdk/build-tools/34.0.0"
PLATFORM="/home/user/android-sdk/platforms/android-34/android.jar"
JDK="/home/user/jdk-11.0.33.1+1"
JAVAC="$JDK/bin/javac"

cd "$PROJECT"

rm -rf build
mkdir -p build/gen build/classes build/dex build/compiled

echo "== 1. aapt2 compile 资源 =="
"$BT/aapt2" compile --dir res -o build/compiled/res.zip

echo "== 2. aapt2 link =="
"$BT/aapt2" link \
  -I "$PLATFORM" \
  --manifest AndroidManifest.xml \
  -o build/app.unsigned.apk \
  --java build/gen \
  build/compiled/res.zip

echo "== 3. javac 编译 =="
find src build/gen -name "*.java" > build/sources.txt
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -classpath "$PLATFORM" -d build/classes @build/sources.txt

echo "== 4. d8 生成 dex =="
find build/classes -name "*.class" > build/classes.txt
"$BT/d8" --lib "$PLATFORM" --release --output build/dex $(cat build/classes.txt)

echo "== 5. 打进 APK =="
cp build/app.unsigned.apk build/app.withdex.apk
cd build/dex
zip -q ../app.withdex.apk classes.dex
cd "$PROJECT"

echo "== 6. 对齐 =="
"$BT/zipalign" -f 4 build/app.withdex.apk build/app.aligned.apk

echo "== 完成 =="
ls -la build/app.aligned.apk
