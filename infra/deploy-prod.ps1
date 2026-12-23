param(
    [Parameter(Mandatory = $true)]
    [string]$DeployDir,

    [Parameter(Mandatory = $true)]
    [string]$ServicesCsv,

    [Parameter(Mandatory = $true)]
    [string]$ImageTag,

    [string]$SyncFromCheckout = "",

    [int]$HealthTimeoutSeconds = 150
)

$ErrorActionPreference = "Stop"

$services = $ServicesCsv.Split(",") | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" }
if ($services.Count -eq 0) {
    Write-Host "No services to deploy."
    exit 0
}

$infraDir = Join-Path $DeployDir "infra"
$envFile = Join-Path $infraDir ".env.prod"
$composeFile = Join-Path $infraDir "docker-compose.prod.yml"

if (-not (Test-Path $envFile)) {
    throw "Missing production env file: $envFile"
}

if ($SyncFromCheckout -and (Test-Path $SyncFromCheckout)) {
    $srcCompose = Join-Path $SyncFromCheckout "infra\docker-compose.prod.yml"
    $srcInitSql = Join-Path $SyncFromCheckout "infra\init-databases.sql"
    $resolvedSrc = (Resolve-Path $srcCompose).Path
    $resolvedDst = if (Test-Path $composeFile) { (Resolve-Path $composeFile).Path } else { $composeFile }
    if ($resolvedSrc -ne $resolvedDst) {
        Copy-Item -Path $srcCompose -Destination $composeFile -Force
        Copy-Item -Path $srcInitSql -Destination (Join-Path $infraDir "init-databases.sql") -Force
        Write-Host "Synced compose & init-databases.sql into $infraDir"
    }
}

$env:IMAGE_TAG = $ImageTag

Write-Host "Deploying services [$($services -join ', ')] with IMAGE_TAG=$ImageTag ..."
Set-Location $DeployDir

& docker compose --env-file $envFile -f $composeFile pull @services
if ($LASTEXITCODE -ne 0) {
    throw "docker compose pull failed with exit code $LASTEXITCODE"
}

& docker compose --env-file $envFile -f $composeFile up -d --no-deps @services
if ($LASTEXITCODE -ne 0) {
    throw "docker compose up failed with exit code $LASTEXITCODE"
}

Write-Host "Waiting for deployed containers to become healthy (timeout: ${HealthTimeoutSeconds}s)..."
$deadline = (Get-Date).AddSeconds($HealthTimeoutSeconds)
$pending = [System.Collections.Generic.List[string]]::new()
foreach ($svc in $services) {
    $pending.Add("bf-$svc")
}

while ($pending.Count -gt 0 -and (Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 5
    foreach ($container in @($pending)) {
        $health = (& docker inspect --format "{{.State.Health.Status}}" $container 2>$null).Trim()
        if ($health -eq "healthy") {
            Write-Host "  [OK] $container is healthy"
            $pending.Remove($container) | Out-Null
        } elseif ($health -eq "unhealthy") {
            Write-Host "  [FAIL] $container reported unhealthy. Recent logs:"
            & docker logs --tail 40 $container
            throw "Container $container failed healthcheck"
        }
    }
}

if ($pending.Count -gt 0) {
    foreach ($container in $pending) {
        Write-Host "  [TIMEOUT] $container still not healthy. Recent logs:"
        & docker logs --tail 40 $container
    }
    throw "Timed out waiting for healthy containers: $($pending -join ', ')"
}

Write-Host "Checking API Gateway /actuator/health..."
$gwResp = Invoke-WebRequest -UseBasicParsing -Uri "http://127.0.0.1:8080/actuator/health" -TimeoutSec 10
if ($gwResp.StatusCode -ne 200) {
    throw "API Gateway healthcheck returned HTTP $($gwResp.StatusCode)"
}
Write-Host "API Gateway healthcheck passed (HTTP 200)."

$prevEap = $ErrorActionPreference
$ErrorActionPreference = "Continue"
$tunnelLogs = (& docker logs --tail 200 bf-cloudflared 2>&1 | ForEach-Object { "$_" }) -join "`n"
$ErrorActionPreference = $prevEap
$tunnelMatches = [regex]::Matches($tunnelLogs, "https://[a-z0-9-]+\.trycloudflare\.com")
if ($tunnelMatches.Count -gt 0) {
    Write-Host "Active Cloudflare Tunnel URL: $($tunnelMatches[$tunnelMatches.Count - 1].Value)"
}

& docker image prune -f | Out-Null
Write-Host "Deployment complete!"
