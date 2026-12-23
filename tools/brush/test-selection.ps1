# Exercise the monitor's independent ranking check without an emulator.
$ErrorActionPreference = 'Stop'
$folder = Join-Path $PSScriptRoot "../../build/brush/test-selection"
New-Item -ItemType Directory -Force -Path $folder | Out-Null

function Test-Selection {
    param([string[]]$Scores, [int]$Steps, [int]$Choice, [double]$Psnr, [switch]$Reject)
    $events = for ($i=0; $i -lt $Scores.Count; $i++) {
        $step = [Math]::Min(100*($i+1),$Steps)
        "SL11 eval=$step psnr=$($Scores[$i]) ssim=0.95"
    }
    @($events) + "SL11 selected=$Choice psnr=$Psnr ssim=0.95 splats=12" |
        Set-Content -LiteralPath "$folder/training.log"
    @{
        totalSteps=$Steps; step=$Choice; psnr=$Psnr; ssim=0.95; splats=12
        checkpoint="checkpoint_$Choice.ply"; metric='mean validation PSNR'
    } | ConvertTo-Json | Set-Content -LiteralPath "$folder/selection.json"
    try {
        $actual = & "$PSScriptRoot/selection.ps1" -Folder $folder -Steps $Steps
    } catch {
        if ($Reject -and $_.Exception.Message -match '^(Incomplete evaluation|Brush selection disagrees)') { return }
        throw
    }
    if ($Reject -or $actual -ne $Choice) { throw "Unexpected selection $actual for $Scores" }
}

Test-Selection @(22) 8 8 22
Test-Selection @(32,32,28) 300 100 32
Test-Selection @(25,33.6,28) 300 200 33.6
Test-Selection @('NaN',30,32) 250 250 32
Test-Selection @(33,28) 200 200 28 -Reject
Test-Selection @(33,28) 200 100 32 -Reject
Test-Selection @(33,28) 300 100 33 -Reject
Test-Selection @('NaN') 100 100 33 -Reject
Write-Host 'Checkpoint selection checks passed.'
