param(
    [string]$Serial,
    [ipaddress]$Phone,
    [ValidateRange(1,65535)][int]$Port=5555,
    [ValidateRange(0,65535)][int]$PairPort=0,
    [string]$Output=(Join-Path $PSScriptRoot "build/remote-captures"),
    [ValidateRange(1,1024)][int]$ReserveGiB=1,
    [switch]$ManualPair
)
$ErrorActionPreference="Stop"
$adb=Join-Path $env:ANDROID_HOME "platform-tools/adb.exe"
if($Phone){
    if($Phone.AddressFamily -ne 'InterNetwork'){throw "Supply the phone's Wi-Fi IPv4 address"}
    if($PairPort){
        & $adb pair "${Phone}:$PairPort"
        if($LASTEXITCODE){throw "Wireless pairing failed"}
    }
    $Serial="${Phone}:$Port"
    & $adb connect $Serial
    if($LASTEXITCODE){throw "Wireless connection failed"}
}
if(!$Serial){
    $devices=@(& $adb devices | ForEach-Object{if($_ -match '^([^\s]+)\s+device$'){$Matches[1]}})
    if($devices.Count -ne 1){throw "Supply -Serial for the paired phone"}
    $Serial=$devices[0]
}
if((& $adb -s $Serial get-state) -ne "device"){throw "Phone must be connected and authorized"}
$argsList=@("serve","--serial",$Serial,"--output",$Output,"--reserve-gib",$ReserveGiB)
if($ManualPair){$argsList+="--manual-pair"}
& python (Join-Path $PSScriptRoot "remote_capture.py") @argsList
