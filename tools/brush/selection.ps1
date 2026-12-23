# Recompute the winner from evaluation messages, independently of Brush's choice.
param([Parameter(Mandatory)][string]$Folder, [Parameter(Mandatory)][ValidateRange(1,2000)][int]$Steps)
$ErrorActionPreference = 'Stop'
$events = Get-Content -LiteralPath "$Folder/training.log"
$best = $null
$expected = [Math]::Min(100,$Steps)
foreach ($line in $events) {
    if ($line -notmatch 'SL11 eval=(\d+) psnr=(\S+) ssim=(\S+)') { continue }
    $step = [int]$Matches[1]
    if ($step -ne $expected) { throw "Expected evaluation $expected, found $step" }
    $expected = if ($step -eq $Steps) { 0 } else { [Math]::Min($step+100,$Steps) }
    $psnr = [single]::Parse($Matches[2],[Globalization.CultureInfo]::InvariantCulture)
    $ssim = [single]::Parse($Matches[3],[Globalization.CultureInfo]::InvariantCulture)
    if (![single]::IsFinite($psnr) -or ![single]::IsFinite($ssim)) { continue }
    if (!$best -or $psnr -gt $best.psnr) {
        $best = [pscustomobject]@{ step=$step; psnr=$psnr; ssim=$ssim }
    }
}
if ($expected -ne 0 -or !$best) { throw 'Incomplete evaluation history or no finite scores' }
$choice = Get-Content -Raw -LiteralPath "$Folder/selection.json" | ConvertFrom-Json
$winner = $best.step
if ($choice.totalSteps -ne $Steps -or $choice.step -ne $winner -or
    $choice.metric -ne 'mean validation PSNR' -or
    $null -eq $choice.psnr -or $null -eq $choice.ssim -or
    $choice.checkpoint -ne "checkpoint_$winner.ply" -or
    [single]$choice.psnr -ne $best.psnr -or [single]$choice.ssim -ne $best.ssim -or
    !($events -match "SL11 selected=$winner ")) {
    throw "Brush selection disagrees with evaluation history. Expected step $winner"
}
$winner
