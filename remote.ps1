param(
    [Parameter(Mandatory)][ipaddress]$Phone,
    [Parameter(Mandatory)][ValidateRange(1,65535)][int]$Port,
    [ValidateRange(0,65535)][int]$PairPort=0,
    [switch]$DisplayOff
)
$ErrorActionPreference="Stop"
if($Phone.AddressFamily -ne 'InterNetwork'){throw "Supply the phone's Wi-Fi IPv4 address"}
$adb="$env:ANDROID_HOME/platform-tools/adb.exe"
$env:ADB=$adb
$client=Get-Command scrcpy.exe -ErrorAction Stop
$serial="${Phone}:$Port"
if($PairPort){
    & $adb pair "${Phone}:$PairPort"
    if($LASTEXITCODE){throw "Pairing failed"}
}
& $adb connect $serial
if((& $adb -s $serial get-state) -ne "device"){throw "Check the connection port on Wireless debugging"}
try{
    & $adb -s $serial shell am start -W -n dev.turtle.cam/.Capture
    if($LASTEXITCODE){throw "Camera launch failed"}
    $flags=@("--serial",$serial,"--no-audio","--no-clipboard-autosync","--max-fps=30","--mouse=uhid","--keyboard=uhid")
    if($DisplayOff){$flags+="--turn-screen-off"}
    & $client.Source @flags
    if($LASTEXITCODE){throw "Remote session failed"}
}finally{& $adb disconnect $serial}
