[CmdletBinding()]
param(
    [string]$DockerPath = 'docker',
    [string]$Image = 'postgres:15-alpine',
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$GradleUserHome = $env:GRADLE_USER_HOME,
    [ValidatePattern('^[A-Za-z0-9_.*$]+$')][string]$TestFilter,
    [string]$OpenApiOutput
)

$ErrorActionPreference = 'Stop'
if (-not (Test-Path -LiteralPath (Join-Path $JavaHome 'bin/java.exe'))) { throw 'A Java 21 installation is required.' }
if ([string]::IsNullOrWhiteSpace($GradleUserHome)) { throw 'A populated Gradle cache is required.' }
& $DockerPath version --format '{{.Server.Version}}'
if ($LASTEXITCODE -ne 0) { throw 'Start Docker Desktop before running this script.' }

$repository = Split-Path $PSScriptRoot -Parent
$qaRoot = [IO.Path]::GetFullPath((Join-Path (Split-Path $repository -Parent) '.local/qa/catalog'))
$runId = [guid]::NewGuid().ToString('N')
$runRoot = Join-Path $qaRoot ('catalog-docker-' + $runId)
$passwordFile = Join-Path $runRoot 'password.txt'
$containerName = 'bf-catalog-qa-' + $runId
$names = @('JAVA_HOME', 'GRADLE_USER_HOME', 'CATALOG_TEST_JDBC_URL', 'CATALOG_TEST_DB_USER', 'CATALOG_TEST_DB_PASSWORD')
$previous = @{}
foreach ($name in $names) { $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }
$result = 1
New-Item -ItemType Directory -Path $runRoot | Out-Null
try {
    $password = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
    [IO.File]::WriteAllText($passwordFile, $password, [Text.UTF8Encoding]::new($false))
    # Resolve the tag once; the entire run uses one image ID. No existing DB/volume is mounted.
    $imageId = & $DockerPath image inspect $Image --format '{{.Id}}'
    if ($LASTEXITCODE -ne 0) { throw "Image not available locally: $Image. Pull the official image first." }
    $container = & $DockerPath run --detach --rm --name $containerName --label "bf.qa.run=$runId" `
        --publish '127.0.0.1::5432' `
        --mount "type=bind,source=$passwordFile,target=/run/secrets/qa-postgres-password,readonly" `
        --env POSTGRES_USER=catalog_test_admin --env POSTGRES_DB=catalog_evidence_test `
        --env POSTGRES_PASSWORD_FILE=/run/secrets/qa-postgres-password `
        --env POSTGRES_HOST_AUTH_METHOD=scram-sha-256 $imageId
    if ($LASTEXITCODE -ne 0) { throw 'Cannot start isolated PostgreSQL container.' }
    $ready = $false
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        & $DockerPath exec $container pg_isready -h 127.0.0.1 -U catalog_test_admin -d catalog_evidence_test | Out-Null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Seconds 1
    }
    if (-not $ready) { throw 'PostgreSQL did not become ready within 60 seconds.' }
    $binding = (& $DockerPath port $container 5432/tcp).Trim()
    if ($LASTEXITCODE -ne 0 -or $binding -notmatch '^127\.0\.0\.1:([0-9]+)$') { throw 'Expected a loopback-only test port.' }
    $testPort = [int]$Matches[1]
    & $DockerPath exec $container psql -U catalog_test_admin -d catalog_evidence_test -tAc 'select version()'
    if ($LASTEXITCODE -ne 0) { throw 'Cannot query test database version.' }
    Write-Output "Isolated Catalog test database ready; image=$imageId; port=$testPort"
    $env:JAVA_HOME = $JavaHome
    $env:GRADLE_USER_HOME = $GradleUserHome
    $env:CATALOG_TEST_JDBC_URL = "jdbc:postgresql://127.0.0.1:$testPort/catalog_evidence_test"
    $env:CATALOG_TEST_DB_USER = 'catalog_test_admin'
    $env:CATALOG_TEST_DB_PASSWORD = $password
    $checkTasks = @(':catalog-service:test', ':catalog-service:build')
    # Catalog only: disposable database, non-owner runtime login inside the tests.
    # No Order provisioning/producer or Inventory source activation.
    $filterArguments = @()
    if ($TestFilter) { $filterArguments = @('--tests', $TestFilter) }
    Push-Location $repository
    try {
        # Redirect inside cmd: Windows PowerShell otherwise turns javac/JVM
        # warnings on stderr into terminating NativeCommandError exceptions.
        # Every argument is fixed here, or constrained by TestFilter's pattern.
        # --tests is an option of the test task, not of the following build task.
        $gradleArguments = @($checkTasks[0]) + @($filterArguments) + @($checkTasks | Select-Object -Skip 1) + @('--rerun-tasks', '--offline', '--console=plain', '--continue', '--max-workers=2', '--no-parallel')
        if ($OpenApiOutput) {
            if ($OpenApiOutput -notmatch '^[A-Za-z0-9_./:\\-]+$') { throw 'OpenApiOutput must be an absolute path without shell metacharacters/spaces.' }
            $gradleArguments += '-PcatalogOpenApiOutput=' + $OpenApiOutput
        }
        $commandLine = '.\gradlew.bat ' + ($gradleArguments -join ' ') + ' 2>&1'
        & $env:ComSpec /d /c $commandLine
        $result = $LASTEXITCODE
    } finally { Pop-Location }
} finally {
    foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process') }
    # Only remove this run's container, after verifying its ownership label/name.
    $owned = & $DockerPath ps -aq --filter "name=^/$containerName`$"
    if ($LASTEXITCODE -ne 0) { throw "Cannot inspect cleanup target; retained test artifacts at $runRoot" }
    if ($owned) {
        $labelsJson = & $DockerPath inspect $owned --format '{{json .Config.Labels}}'
        if ($LASTEXITCODE -ne 0) { throw 'Cannot verify container cleanup ownership.' }
        $labels = $labelsJson | ConvertFrom-Json
        $actualName = & $DockerPath inspect $owned --format '{{.Name}}'
        if ($LASTEXITCODE -ne 0 -or $labels.'bf.qa.run' -ne $runId -or $actualName -ne "/$containerName") {
            throw 'Refusing cleanup of a container not owned by this run.'
        }
        & $DockerPath rm --force --volumes $owned | Out-Null
        if ($LASTEXITCODE -ne 0) { throw "Container cleanup failed; artifacts retained at $runRoot" }
    }
    $resolved = Get-Item -LiteralPath $runRoot
    if ($resolved.Parent.FullName -ne $qaRoot -or $resolved.Name -notmatch '^catalog-docker-[a-f0-9]{32}$') {
        throw 'Refusing filesystem cleanup outside the task QA directory.'
    }
    Remove-Item -LiteralPath $resolved.FullName -Recurse -Force
    Write-Output 'Removed isolated PostgreSQL container/volume and temporary password file.'
}
exit $result
