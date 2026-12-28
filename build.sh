#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
umask 077
mkdir -p .local build/dex
python3 prepare.py
D="$PWD/.local/tools"
S=app/src/main
K="$D/kotlin-stdlib.jar:$D/kotlinx-coroutines-core-jvm.jar"
compiler="$D/kotlin-compiler-embeddable.jar:$D/kotlin-daemon-embeddable.jar:$D/kotlin-script-runtime.jar:$D/kotlin-reflect.jar:$K:$D/annotations.jar"
kotlinc_local() {
  java -Xmx2g -cp "$compiler" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -jvm-target 1.8 -Xexplicit-backing-fields -no-reflect -no-stdlib "$@"
}
kotlinc_local -classpath "$D/android.jar:$K:$D/ort-classes.jar" vendor/gkd "$S/kotlin" -d build/app.jar
if [[ "$#" -gt 0 ]]; then
  if [[ ! -f "$D/onnxruntime.jar" ]]; then
    curl -fsSL --retry 3 https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime/1.22.0/onnxruntime-1.22.0.jar -o "$D/onnxruntime.jar"
  fi
  kotlinc_local -classpath "$K:build/app.jar:$D/onnxruntime.jar" local-tests -d build/tests.jar
  java -Djava.awt.headless=true -cp "build/tests.jar:build/app.jar:$K:$D/onnxruntime.jar" local.dramaswipe.VerifyKt "$@"
fi
java -Xmx2g -cp "$D/r8.jar" com.android.tools.r8.D8 --release --min-api 29 \
  --lib "$D/android.jar" --output build/dex build/app.jar "$D/kotlin-stdlib.jar" \
  "$D/kotlinx-coroutines-core-jvm.jar" "$D/ort-classes.jar" "$D/annotations.jar"
"$D/aapt2" compile --dir "$S/res" -o build/res.zip
"$D/aapt2" link --manifest "$S/AndroidManifest.xml" -I "$D/android.jar" -A "$S/assets" \
  -o build/package.apk build/res.zip
(cd build/dex && zip -q ../package.apk classes.dex)
(cd build/native && zip -q ../package.apk lib/arm*/libonnxruntime*.so)
DYLD_LIBRARY_PATH="$D" "$D/zipalign" -f -P 16 4 build/package.apk build/aligned.apk
key=.local/drama.p12
if [[ ! -e "$key" && ! -e .local/signing.pass ]]; then
  python3 -c 'import secrets;print(secrets.token_urlsafe(32))' > .local/signing.pass
  keytool -genkeypair -keystore "$key" -storetype PKCS12 -storepass:file .local/signing.pass \
    -alias drama -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=DramaSwipe local build' -noprompt
fi
out=build/DramaSwipe-1.1.1.apk
java -jar "$D/apksigner.jar" sign --ks "$key" --ks-pass file:.local/signing.pass \
  --ks-key-alias drama --v4-signing-enabled false --out "$out" build/aligned.apk
java -jar "$D/apksigner.jar" verify -v "$out"
DYLD_LIBRARY_PATH="$D" "$D/zipalign" -c -P 16 4 "$out"
"$D/aapt2" dump badging "$out" > build/badging.txt
"$D/aapt2" dump permissions "$out" > build/permissions.txt
cat build/permissions.txt
if grep -Eq 'uses-permission|INTERNET' build/permissions.txt; then exit 1; fi
grep -E "^(package:|minSdkVersion:|targetSdkVersion:|native-code:|provides-component:|application-label:)" build/badging.txt
shasum -a 256 "$out"
