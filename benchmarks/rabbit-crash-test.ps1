# RabbitMQ crash test: submit jobs, restart RabbitMQ partway, count jobs that never finish.
param(
    [int]$Jobs = 1000,          # how many jobs to submit
    [int]$RestartAt = 300,      # restart RabbitMQ when submitting this job
    [int]$WaitSeconds = 180,    # max time to wait for jobs to finish afterwards
    [string]$Label = "before"   # results folder: before / after
)
$ErrorActionPreference = "Stop"
$base = "http://localhost:8080"
$repo = (Get-Location).Path

# 1. Fresh user + login (tokens expire after 1 hour, so always log in here)
$stamp = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
$user = @{ username = "crash$stamp"; password = "benchpass123" } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri "$base/auth/register" -ContentType "application/json" -Body $user | Out-Null
$token = (Invoke-RestMethod -Method Post -Uri "$base/auth/login" -ContentType "application/json" -Body $user).token
$headers = @{ Authorization = "Bearer $token" }
$body = @{ repoUrl = "https://github.com/x/y"; branch = "main"; command = "echo crash" } | ConvertTo-Json

# 2. Submit jobs; restart RabbitMQ in the background partway through
$accepted = 0
$rejected = 0
$restart = $null
Write-Host "Submitting $Jobs jobs as crash$stamp ..."
for ($i = 1; $i -le $Jobs; $i++) {
    if ($i -eq $RestartAt) {
        Write-Host "  >> Restarting RabbitMQ at job $i"
        $restart = Start-Job -ScriptBlock {
            param($dir) Set-Location $dir; cmd /c "docker compose restart rabbitmq >nul 2>&1"
        } -ArgumentList $repo
    }
    try {
        Invoke-RestMethod -Method Post -Uri "$base/api/jobs" -ContentType "application/json" `
            -Headers $headers -Body $body -TimeoutSec 30 | Out-Null
        $accepted++
    } catch {
        $rejected++
    }
}
Write-Host "Submitted: accepted=$accepted rejected=$rejected"
if ($restart) { Wait-Job $restart | Out-Null; Receive-Job $restart -ErrorAction SilentlyContinue | Out-Null; Remove-Job $restart }
# 3. Wait until nothing is PENDING or RUNNING, or until time runs out
$deadline = (Get-Date).AddSeconds($WaitSeconds)
do {
    Start-Sleep -Seconds 10
        $all = @(Invoke-RestMethod -Uri "$base/api/jobs" -Headers $headers | ForEach-Object { $_ })
    $unfinished = @($all | Where-Object { $_.status -eq "PENDING" -or $_.status -eq "RUNNING" }).Count
    Write-Host ("  {0:HH:mm:ss}  unfinished: {1}" -f (Get-Date), $unfinished)
} while ($unfinished -gt 0 -and (Get-Date) -lt $deadline)

# 4. Count and save
$counts = @{}
$all | Group-Object status | ForEach-Object { $counts[$_.Name] = $_.Count }
$lost = @($all | Where-Object { $_.status -eq "PENDING" -or $_.status -eq "RUNNING" })

$result = [ordered]@{
    test        = "rabbit-crash"
    date        = (Get-Date).ToString("s")
    commit      = (git rev-parse --short HEAD)
    jobs        = $Jobs
    restartAt   = $RestartAt
    waitSeconds = $WaitSeconds
    accepted    = $accepted
    rejected    = $rejected
    statusCount = $counts
    lost        = $lost.Count
    lostIds     = @($lost | Select-Object -First 20 -ExpandProperty id)
}
$file = "benchmarks\results\$Label\rabbit-crash-$stamp.json"
$result | ConvertTo-Json -Depth 5 | Set-Content $file
Write-Host ""
Write-Host "LOST: $($lost.Count) of $accepted accepted jobs   (saved to $file)"
