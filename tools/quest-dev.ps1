[CmdletBinding(PositionalBinding = $false)]
param(
    [Parameter(Mandatory, Position = 0)][ValidateSet("capture", "tap", "swipe", "back", "recenter")][string]$Cmd,
    [Parameter(ValueFromRemainingArguments)][float[]]$Coords = @(),
    [float]$Scale = 1
)
$OutDir = "$PSScriptRoot\..\build\quest-run"
$pkg = "com.anthonyla.hotaru.quest"
$panels = @("window", "controls")
if ($Cmd -eq "capture") { adb shell run-as $pkg rm -f ($panels | ForEach-Object { "files/dev/$_.png" }) }

$bc = @("shell", "am", "broadcast", "-a", "com.anthonyla.hotaru.DEV", "-p", $pkg, "--es", "cmd", $Cmd)
$names = @("x", "y", "x2", "y2")
if ($Scale -ne 1) { $bc += @("--ef", "scale", "$Scale") }
for ($i = 0; $i -lt $Coords.Count; $i++) { $bc += @("--ef", $names[$i], "$($Coords[$i])") }
adb @bc | Out-Null

if ($Cmd -eq "capture") {
    New-Item -ItemType Directory -Force $OutDir | Out-Null
    foreach ($p in $panels) {
        $file = Join-Path $OutDir "$p.png"
        Remove-Item $file -ErrorAction SilentlyContinue
        adb shell run-as $pkg ls "files/dev/$p.png" 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) { cmd /c "adb exec-out run-as $pkg cat files/dev/$p.png > `"$file`"" }
    }
    cmd /c "adb exec-out screencap -p > `"$(Join-Path $OutDir 'eyes.png')`""
    Write-Host "captured to $OutDir"
}
