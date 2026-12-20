param([switch]$RotateCredential)

$ErrorActionPreference = 'Stop'
$envFile = Join-Path $PSScriptRoot '.env.prod'
$serverDir = Join-Path $PSScriptRoot 'secrets/access-verify'
$clientDir = Join-Path $PSScriptRoot 'secrets/access-verify-client'
$serverCert = Join-Path $serverDir 'auth-service.pem'
$serverKey = Join-Path $serverDir 'auth-service.key'
$grantsFile = Join-Path $serverDir 'grants-source.json'
$trustStore = Join-Path $clientDir 'cacerts'
$utf8 = [Text.UTF8Encoding]::new($false)

$config = [IO.File]::ReadAllText($envFile)
$newline = if ($config.Contains("`r`n")) { "`r`n" } else { "`n" }
$credentialPattern = '(?m)^GATEWAY_ACCESS_VERIFY_CREDENTIAL=([^\r\n]*)'
$credential = [regex]::Match($config, $credentialPattern).Groups[1].Value.Trim().Trim('"').Trim("'")
if ($credential -and $credential -notmatch '^[A-Za-z0-9_-]{43}$' -and -not $RotateCredential) {
    throw 'GATEWAY_ACCESS_VERIFY_CREDENTIAL is invalid. Use -RotateCredential to replace it.'
}

New-Item -ItemType Directory -Force -Path $serverDir, $clientDir | Out-Null
if ((Test-Path -LiteralPath $serverCert) -xor (Test-Path -LiteralPath $serverKey)) {
    throw 'The Auth TLS key and certificate must be provisioned as a pair.'
}
if (-not (Test-Path -LiteralPath $serverCert)) {
    $previousConversion = $env:MSYS2_ARG_CONV_EXCL
    try {
        $env:MSYS2_ARG_CONV_EXCL = '*'
        & openssl req -x509 -nodes -newkey rsa:3072 -sha256 -days 365 -subj '/CN=auth-service' `
            -addext 'basicConstraints=critical,CA:FALSE' -addext 'keyUsage=critical,digitalSignature,keyEncipherment' `
            -addext 'subjectAltName=DNS:auth-service' -addext 'extendedKeyUsage=serverAuth' `
            -out $serverCert -keyout $serverKey 2>$null
        if ($LASTEXITCODE -ne 0) { throw 'Could not create the Auth TLS certificate.' }
    } finally {
        $env:MSYS2_ARG_CONV_EXCL = $previousConversion
    }
}

if (-not (Test-Path -LiteralPath $trustStore)) {
    $gatewayImage = (docker inspect bf-api-gateway --format '{{.Image}}').Trim()
    if ($LASTEXITCODE -ne 0 -or $gatewayImage -notmatch '^sha256:[a-f0-9]{64}$') {
        throw 'The existing Gateway container is required to seed the Java trust store.'
    }
    $temporaryStore = Join-Path $clientDir 'cacerts.tmp'
    Copy-Item -LiteralPath $serverCert -Destination (Join-Path $clientDir 'auth-service.pem') -Force
    docker cp 'bf-api-gateway:/opt/java/openjdk/lib/security/cacerts' $temporaryStore
    if ($LASTEXITCODE -ne 0) { throw 'Could not copy the default Java trust store.' }
    docker run --rm --pull never --network none --user root --entrypoint keytool `
        --mount "type=bind,source=$clientDir,target=/trust" $gatewayImage `
        -importcert -noprompt -alias bf-auth-access-verify -file /trust/auth-service.pem `
        -keystore /trust/cacerts.tmp -storepass changeit
    if ($LASTEXITCODE -ne 0) { throw 'Could not trust the internal Auth certificate.' }
    Move-Item -LiteralPath $temporaryStore -Destination $trustStore
}

if (!$credential -or $RotateCredential) {
    $encoded = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
    $credential = $encoded.TrimEnd('=').Replace('+', '-').Replace('/', '_')
}
$fingerprint = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData(
    [Text.Encoding]::UTF8.GetBytes($credential))).ToLowerInvariant()
if (!(Test-Path -LiteralPath $grantsFile) -or $RotateCredential) {
    $now = [DateTimeOffset]::UtcNow
    $grant = [ordered]@{
        credentialId = [Guid]::NewGuid().ToString()
        verifier = $fingerprint
        serviceId = 'api-gateway'
        audience = 'auth-service'
        environment = 'prod'
        actions = @('ACCESS_VERIFY')
        grantRevision = '1'
        enabled = $true
        notBefore = $now.AddMinutes(-1).ToString('yyyy-MM-ddTHH:mm:ssZ')
        expiresAt = $now.AddDays(29).ToString('yyyy-MM-ddTHH:mm:ssZ')
    }
    [IO.File]::WriteAllText($grantsFile, (ConvertTo-Json -InputObject @($grant) -Depth 4), $utf8)
} else {
    $grant = @(Get-Content -LiteralPath $grantsFile -Raw | ConvertFrom-Json |
        Where-Object { $_.serviceId -eq 'api-gateway' -and $_.verifier -eq $fingerprint })
    if ($grant.Count -ne 1 -or [DateTimeOffset]$grant[0].expiresAt -le [DateTimeOffset]::UtcNow) {
        throw 'The Gateway grant is missing, mismatched or expired. Use -RotateCredential.'
    }
}

$settings = [ordered]@{
    ACCESS_VERIFY_TLS_ENABLED = 'true'
    ACCESS_VERIFY_URI = 'https://auth-service:8443/internal/auth/v1/access-verify'
    GATEWAY_ACCESS_VERIFY_CREDENTIAL = $credential
    ACCESS_VERIFY_JAVA_TOOL_OPTIONS = '"-Djavax.net.ssl.trustStore=/app/access-verify-client/cacerts"'
}
foreach ($name in $settings.Keys) {
    $pattern = '(?m)^' + [regex]::Escape($name) + '=[^\r\n]*'
    $matches = [regex]::Matches($config, $pattern)
    if ($matches.Count -gt 1) { throw "Duplicate setting: $name" }
    $line = "$name=$($settings[$name])"
    if ($matches.Count) {
        $match = $matches[0]
        $config = $config.Remove($match.Index, $match.Length).Insert($match.Index, $line)
    } else {
        if ($config -and -not $config.EndsWith("`n")) { $config += $newline }
        $config += $line + $newline
    }
}
[IO.File]::WriteAllText($envFile, $config, $utf8)
Write-Output 'Prepared Auth TLS, Gateway trust and the access-verification grant without printing credentials.'
