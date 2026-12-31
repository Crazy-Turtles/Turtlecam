param([ValidateSet("arm64-v8a","x86_64")][string]$Abi="arm64-v8a",[switch]$PackageOnly,[switch]$Release,[string]$SigningKey,[string]$SigningAlias)
$ErrorActionPreference="Stop"
if($Release -and (!$SigningKey -or !$SigningAlias -or !$env:TURTLECAM_STORE_PASSWORD)){throw "Release requires SigningKey, SigningAlias and TURTLECAM_STORE_PASSWORD"}
$profile=if($Release){"release"}else{"debug"}
Set-Location $PSScriptRoot
function Invoke-Checked([string]$Program,[string[]]$Arguments){
    & $Program @Arguments
    if($LASTEXITCODE -ne 0){throw "$Program failed ($LASTEXITCODE)"}
}
$rev="a6d4262a4d2b5cb75faf609b9e325e4df08f78c4"
if(!(Test-Path .deps/gpui-mobile)){
    Invoke-Checked git @("init",".deps/gpui-mobile")
    Invoke-Checked git @("-C",".deps/gpui-mobile","fetch","--depth=1","https://github.com/itsbalamurali/gpui-mobile.git",$rev)
    Invoke-Checked git @("-C",".deps/gpui-mobile","checkout","--detach","FETCH_HEAD")
}
if((git -C .deps/gpui-mobile rev-parse HEAD) -ne $rev){throw "Unexpected GPUI revision"}
$target=if($Abi -eq "arm64-v8a"){"aarch64-linux-android"}else{"x86_64-linux-android"}
$sdk=$env:ANDROID_HOME
$bin="$sdk/ndk/28.0.12674087/toolchains/llvm/prebuilt/windows-x86_64/bin"
$bt="$sdk/build-tools/35.0.0"
$api="$sdk/platforms/android-35/android.jar"
$id=$target.Replace("-","_")
Set-Item "Env:CC_$id" "$bin/${target}33-clang.cmd"
Set-Item "Env:CXX_$id" "$bin/${target}33-clang++.cmd"
Set-Item "Env:AR_$id" "$bin/llvm-ar.exe"
Set-Item "Env:CARGO_TARGET_$($id.ToUpper())_LINKER" "$bin/${target}33-clang.cmd"
Set-Item "Env:CARGO_TARGET_$($id.ToUpper())_RUSTFLAGS" "-C link-arg=-Wl,-z,max-page-size=16384"
if(!$PackageOnly){
    Invoke-Checked cargo @("+stable","test","--locked","-p","turtle-core")
    $cargoArgs=@("+stable","build","--locked","-p","turtlecam","--target",$target)
    if($Release){$cargoArgs+="--release"}
    Invoke-Checked cargo $cargoArgs
}
$out=if($Release){"build/$Abi/release"}else{"build/$Abi"}
New-Item -ItemType Directory -Force "$out/classes","$out/lib/$Abi" | Out-Null
Copy-Item "target/$target/$profile/libturtlecam.so" "$out/lib/$Abi/"
Invoke-Checked "$bin/${target}33-clang.cmd" @("-shared","-fPIC","-O3","-Wl,-z,max-page-size=16384","android/shared_buffer.c","-landroid","-lnativewindow","-lEGL","-lGLESv3","-o","$out/lib/$Abi/libturtlebuffer.so")
Invoke-Checked javac @("--release","11","-cp",$api,"-d","$out/classes","android/Grade.java","android/TakeMux.java","android/Framing.java","android/Updater.java","android/RecordingWatch.java","android/CaptureTrace.java","android/JoinService.java","android/Profile.java","android/Capture.java","android/CaptureService.java","android/Controls.java","android/GpuPreview.java","android/RemoteLink.java","android/RawWriter.java","android/SyncAudio.java","android/SurfaceVideo.java","android/ShotReport.java","android/ClipDng.java","android/RawCheck.java","android/RawEncoder.java","android/SharedInput.java","android/Lut.java","android/MotionLog.java","android/MotionCrop.java","android/Probe.java",".deps/gpui-mobile/src/android/java/dev/gpui/mobile/GpuiPlatformView.java")
Invoke-Checked jar @("cf","$out/capture.jar","-C","$out/classes",".")
Invoke-Checked "$bt/d8.bat" @("--lib",$api,"--min-api","33","--output",$out,"$out/capture.jar")
 $manifest="android/AndroidManifest.xml"
if($Release){
    $manifest="$out/AndroidManifest.xml"
    (Get-Content android/AndroidManifest.xml -Raw).Replace('android:debuggable="true"','android:debuggable="false"').Replace('TurtleCam Dev','TurtleCam') | Set-Content $manifest
}
Add-Type -AssemblyName System.Drawing
New-Item -ItemType Directory -Force "$out/res/mipmap-xxxhdpi" | Out-Null
$logo=[System.Drawing.Image]::FromFile((Resolve-Path cam_logo.jpeg).Path)
try {
    $icon=[System.Drawing.Bitmap]::new($logo,192,192)
    try { $icon.Save("$out/res/mipmap-xxxhdpi/turtle.png",[System.Drawing.Imaging.ImageFormat]::Png) }
    finally { $icon.Dispose() }
} finally { $logo.Dispose() }
Invoke-Checked "$bt/aapt2.exe" @("compile","--dir","$out/res","-o","$out/res.zip")
Invoke-Checked "$bt/aapt2.exe" @("link","$out/res.zip","-I",$api,"--manifest",$manifest,"-o","$out/base.apk")
Invoke-Checked jar @("uf","$out/base.apk","-C",$out,"classes.dex","-C",$out,"lib")
Invoke-Checked "$bt/zipalign.exe" @("-f","-P","16","4","$out/base.apk","$out/aligned.apk")
if(!$Release -and !(Test-Path build/debug.p12)){
    Invoke-Checked keytool @("-genkeypair","-keystore","build/debug.p12","-alias","debug","-storepass","android","-keyalg","RSA","-validity","3650","-dname","CN=TurtleCam Debug")
}
$apk="$out/TurtleCam-$profile.apk"
if($Release){Invoke-Checked "$bt/apksigner.bat" @("sign","--ks",$SigningKey,"--ks-key-alias",$SigningAlias,"--ks-pass","env:TURTLECAM_STORE_PASSWORD","--out",$apk,"$out/aligned.apk")}
else{Invoke-Checked "$bt/apksigner.bat" @("sign","--ks","build/debug.p12","--ks-pass","pass:android","--out",$apk,"$out/aligned.apk")}
Invoke-Checked "$bt/apksigner.bat" @("verify","--verbose",$apk)
Write-Output "Built $apk"
