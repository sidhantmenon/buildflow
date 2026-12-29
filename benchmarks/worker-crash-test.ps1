# Worker crash test: kill the worker running a job, measure how long until the job runs again.
param(
    [int]$Runs = 50,            # how many kill rounds
    [int]$MaxWait = 180,        # seconds per round to wait for recovery + finish
    [string]$Label = "before"   # results folder: before / after
)
$ErrorActionPreference = "Stop"
$base = "http://localhost:8080"

# 1. Fresh user + login
$stamp = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
$user = @{ username = "kill$stamp"; password = "benchpass123" } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri "$base/auth/register" -ContentType "application/json" -Body $user | Out-Null
# Log in and store the token. Called every round, because tokens expire after 1 hour.
function Connect-Bench {
    $t = (Invoke-RestMethod -Method Post -Uri "$base/auth/login" -ContentType "application/json" -Body $user).token
    $script:headers = @{ Authorization = "Bearer $t" }
}
Connect-Bench
$body = @{ repoUrl = "https://github.com/x/y"; branch = "main"; command = "sleep 15 && echo done" } | ConvertTo-Json

function Get-BuildJob($id) {
    Invoke-RestMethod -Uri "$base/api/jobs/$id" -Headers $headers
}

$rows = @()
for ($r = 1; $r -le $Runs; $r++) {
    # 2. Make sure 3 workers are up (brings back the one killed last round)
    cmd /c "docker compose up -d --scale worker=3 >nul 2>&1"
    Start-Sleep -Seconds 5
    Connect-Bench

    # 3. Submit a job and wait until a worker is running it
    $id = (Invoke-RestMethod -Method Post -Uri "$base/api/jobs" -ContentType "application/json" `
            -Headers $headers -Body $body).id
    $deadline = (Get-Date).AddSeconds(30)
    do {
        Start-Sleep -Milliseconds 500
        $j = Get-BuildJob $id
    } while ($j.status -ne "RUNNING" -and (Get-Date) -lt $deadline)

    if ($j.status -ne "RUNNING") {
        Write-Host "Run $r : job $id never started"
        $rows += [pscustomobject]@{ run = $r; jobId = $id; note = "never started" }
        continue
    }

    # 4. Kill the container running it. workerId = "<containerId>-<8 random chars>"
    $oldWorker = $j.workerId
    $container = $oldWorker.Substring(0, $oldWorker.LastIndexOf('-'))
    Start-Sleep -Seconds 3
    cmd /c "docker kill $container >nul 2>&1"
    $killAt = Get-Date

    # 5. Poll every second: when does a different worker pick it up, and does it finish?
    $recovery = $null
    $newWorker = $null
    $deadline = $killAt.AddSeconds($MaxWait)
    do {
        Start-Sleep -Seconds 1
        $j = Get-BuildJob $id
        if ($null -eq $recovery -and $j.workerId -and $j.workerId -ne $oldWorker) {
            $recovery = [math]::Round(((Get-Date) - $killAt).TotalSeconds, 1)
            $newWorker = $j.workerId
        }
    } while ($j.status -ne "SUCCESS" -and $j.status -ne "FAILED" -and (Get-Date) -lt $deadline)

    $rows += [pscustomobject]@{
        run          = $r
        jobId        = $id
        killedWorker = $oldWorker
        newWorker    = $newWorker
        recoverySec  = $recovery
        finalStatus  = $j.status
        retryCount   = $j.retryCount
    }
    Write-Host ("Run {0,2}: job {1}  recovered in {2}s  final={3}  retries={4}" -f `
        $r, $id, $recovery, $j.status, $j.retryCount)
}

# 6. Summary
$times = @($rows | Where-Object { $null -ne $_.recoverySec } | ForEach-Object { $_.recoverySec } | Sort-Object)
function Get-Pct($arr, $p) {
    if ($arr.Count -eq 0) { return $null }
    $arr[[math]::Max(0, [math]::Ceiling($p / 100 * $arr.Count) - 1)]
}
# "never started" rounds had no kill, so they say nothing about crash recovery
$neverStarted = @($rows | Where-Object { $_.note -eq "never started" }).Count
$lost = @($rows | Where-Object { $_.note -ne "never started" -and $_.finalStatus -ne "SUCCESS" }).Count

$result = [ordered]@{
    test            = "worker-crash"
    date            = (Get-Date).ToString("s")
    commit          = (git rev-parse --short HEAD)
    runs            = $Runs
    recovered       = $times.Count
    lost            = $lost
    neverStarted    = $neverStarted
    recoveryMinSec  = Get-Pct $times 0
    recoveryMedSec  = Get-Pct $times 50
    recoveryP95Sec  = Get-Pct $times 95
    recoveryMaxSec  = Get-Pct $times 100
    usedRetry       = @($rows | Where-Object { $_.retryCount -gt 0 }).Count
    overwritten     = "not possible in this test (killed worker cannot write)"
    rows            = $rows
}
$file = "benchmarks\results\$Label\worker-crash-$stamp.json"
$result | ConvertTo-Json -Depth 5 | Set-Content $file
Write-Host ""
Write-Host "LOST: $lost of $Runs   never started: $neverStarted   recovery: median=$($result.recoveryMedSec)s  p95=$($result.recoveryP95Sec)s  max=$($result.recoveryMaxSec)s"
Write-Host "Saved to $file"
