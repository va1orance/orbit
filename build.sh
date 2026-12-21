#!/bin/bash
set -eu
cd "$(dirname "$0")"
sdk=${SDK:-../sdk}
bt=$sdk/android-15
jar=$sdk/android-35/android.jar
cc=${NDK:-$sdk/android-ndk-r27c}/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android30-clang++
libs=lib/arm64-v8a
rm -rf out/classes out/dex && mkdir -p out/classes out/dex
"$cc" -Wno-deprecated-declarations -O3 -std=c++17 -shared -fPIC -Iinclude engine.cpp -o $libs/liborbit.so -L$libs -lllama -lggml -lggml-base -static-libstdc++ -ldl -Wl,-z,max-page-size=16384 -Wl,--no-undefined -s
$bt/aapt2 compile --dir res -o out/res.zip
$bt/aapt2 link -I "$jar" --manifest AndroidManifest.xml -A assets -o out/raw.apk out/res.zip
javac --release 11 -cp "$jar:libs/sherpa-onnx.jar:libs/kotlin-stdlib.jar" -d out/classes *.java
$bt/d8 --min-api 30 --lib "$jar" --output out/dex out/classes/local/orbit/*.class libs/sherpa-onnx.jar libs/kotlin-stdlib.jar
zip -q -j out/raw.apk out/dex/classes.dex
zip -q out/raw.apk $libs/lib{orbit,llama,ggml,ggml-base,ggml-vulkan,ggml-opencl,ggml-hexagon,ggml-cpu-*,ggml-htp-*,sherpa-onnx-jni}.so
$bt/zipalign -f 4 out/raw.apk out/aligned.apk
if [ ! -f signing.p12 ]; then keytool -genkeypair -keystore signing.p12 -storepass "$PASS" -alias orbit -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=Orbit Local'; fi
$bt/apksigner sign --ks signing.p12 --ks-pass env:PASS --out Orbit.apk out/aligned.apk
$bt/apksigner verify --verbose Orbit.apk
