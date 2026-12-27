$ErrorActionPreference="Stop"
$bt="$env:ANDROID_HOME/build-tools/35.0.0"
$api="$env:ANDROID_HOME/platforms/android-35/android.jar"
$out="build/button-check"
New-Item -ItemType Directory -Force "$out/classes" | Out-Null
javac --release 11 -cp "$api;build/arm64-v8a/classes" -d "$out/classes" phone-tests/Buttons.java
if($LASTEXITCODE){throw "javac"}
jar cf "$out/button.jar" -C "$out/classes" .
& "$bt/d8.bat" --lib $api --classpath build/arm64-v8a/capture.jar --min-api 33 --output $out "$out/button.jar"
if($LASTEXITCODE){throw "dex"}
& "$bt/aapt2.exe" link -I $api --manifest phone-tests/AndroidManifest.xml -o "$out/base.apk"
jar uf "$out/base.apk" -C $out classes.dex
& "$bt/zipalign.exe" -f 4 "$out/base.apk" "$out/aligned.apk"
& "$bt/apksigner.bat" sign --ks build/debug.p12 --ks-pass pass:android --out "$out/buttons.apk" "$out/aligned.apk"
