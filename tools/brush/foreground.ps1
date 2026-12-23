# Both fixtures fit inside a 1 m radius about the synthetic orbit target.
# Run after verify.ps1 has checked the pinned 14-float Brush layout.
param([Parameter(Mandatory)][string]$Folder)
$ErrorActionPreference = 'Stop'
$bytes = [IO.File]::ReadAllBytes((Resolve-Path -LiteralPath "$Folder/best.ply").Path)
$header = [Text.Encoding]::ASCII.GetString($bytes,0,[Math]::Min(4096,$bytes.Length))
$end = $header.IndexOf("end_header`n")
if ($end -lt 0) { throw 'Expected a Brush PLY header' }
$offset = $end + "end_header`n".Length
$header = $header.Substring(0,$offset)
$kept = 0
$stride = 14*4
for ($i=$offset; $i -lt $bytes.Length; $i+=$stride) {
    $x = [BitConverter]::ToSingle($bytes,$i)
    $y = [BitConverter]::ToSingle($bytes,$i+4)
    $z = [BitConverter]::ToSingle($bytes,$i+8) + 1.6
    if ($x*$x + $y*$y + $z*$z -le 1.0) {
        [Array]::Copy($bytes,$i,$bytes,$offset+$kept*$stride,$stride)
        $kept++
    }
}
if (!$kept) { throw 'No splats inside the synthetic scene bounds' }
$header = $header -replace 'element vertex [0-9]+',"element vertex $kept"
$path = Join-Path (Resolve-Path -LiteralPath $Folder).Path 'foreground.ply'
$file = [IO.File]::Create($path)
try {
    $prefix = [Text.Encoding]::ASCII.GetBytes($header)
    $file.Write($prefix,0,$prefix.Length)
    $file.Write($bytes,$offset,$kept*$stride)
} finally { $file.Dispose() }
& "$PSScriptRoot/verify.ps1" $path -ExpectedCount $kept
Write-Host "Saved $kept foreground splats in $path"
