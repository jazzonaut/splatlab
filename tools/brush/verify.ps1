# Check the pinned Brush degree-zero export before reporting a completed trial.
param([Parameter(Mandatory)][string]$Ply, [int]$ExpectedCount)
$ErrorActionPreference = 'Stop'
$bytes = [IO.File]::ReadAllBytes((Resolve-Path -LiteralPath $Ply).Path)
$header = [Text.Encoding]::ASCII.GetString($bytes,0,[Math]::Min(4096,$bytes.Length))
$end = $header.IndexOf("end_header`n")
if ($end -lt 0) { throw 'No PLY header terminator' }
$lines = $header.Substring(0,$end).Split("`n")
$vertex = @($lines -match '^element vertex [0-9]+$')
if ($vertex.Count -ne 1) { throw 'Expected one vertex count' }
$count = [int]$vertex[0].Split(' ')[2]
if ($PSBoundParameters.ContainsKey('ExpectedCount') -and $count -ne $ExpectedCount) {
    throw "Expected $ExpectedCount splats from selection.json, found $count"
}
if ($lines[0] -ne 'ply' -or $lines[1] -ne 'format binary_little_endian 1.0' -or
    $count -lt 1 -or $count -gt 16384 -or $lines -notcontains 'comment Exported from Brush') {
    throw 'Unexpected Brush export format or splat count'
}
$fields = 'x y z scale_0 scale_1 scale_2 opacity rot_0 rot_1 rot_2 rot_3 f_dc_0 f_dc_1 f_dc_2'
$properties = $lines -match '^property '
if ((($properties -replace '^property float ','') -join ' ') -ne $fields) {
    throw 'Unexpected Gaussian attributes'
}
$offset = $end + "end_header`n".Length
if ($bytes.Length -ne $offset + $count*14*4) { throw 'Incorrect payload size' }
for ($i=$offset; $i -lt $bytes.Length; $i+=4) {
    if (![single]::IsFinite([BitConverter]::ToSingle($bytes,$i))) {
        throw "Non-finite Gaussian attribute at byte $i"
    }
}
Write-Host "Verified $count splats with 14 finite attributes each."
