param([switch]$Setup)

function Get-PhotoR2Path {
    $workspace = (Resolve-Path "$PSScriptRoot/../../..").Path
    $id = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData(
        [Text.Encoding]::UTF8.GetBytes($workspace.ToLowerInvariant())))
    Join-Path $env:LOCALAPPDATA "BF-Platform/$id/photos-r2.xml"
}

function Get-PhotoTrustStore($directory, $password) {
    $local = "$directory/truststore.p12"
    $publicRoots = "$env:JAVA_HOME/lib/security/cacerts"
    $target = "$directory/catalog-r2-trust.p12"
    if (Test-Path -LiteralPath $target) {
        $built = (Get-Item $target).LastWriteTimeUtc
        if ($built -gt (Get-Item $local).LastWriteTimeUtc -and
            $built -gt (Get-Item $publicRoots).LastWriteTimeUtc) { return $target }
    }
    $tempStore = "$target.$([guid]::NewGuid()).tmp"
    Copy-Item -LiteralPath $local -Destination $tempStore
    $env:BF_PHOTO_STORE_PASS = $password
    try {
        & "$env:JAVA_HOME/bin/keytool.exe" -importkeystore -srckeystore $publicRoots -srcstorepass changeit -destkeystore $tempStore -deststoretype PKCS12 -deststorepass:env BF_PHOTO_STORE_PASS -noprompt *> $null
        if ($LASTEXITCODE) { throw 'Could not prepare Catalog R2 trust store' }
        [IO.File]::Move($tempStore, $target, $true)
    } finally {
        Remove-Item Env:BF_PHOTO_STORE_PASS -ErrorAction SilentlyContinue
        if (Test-Path -LiteralPath $tempStore) { Remove-Item -LiteralPath $tempStore }
    }
    return $target
}

function Get-PhotoR2Environment($config) {
    if ($config.Account -cnotmatch '^[a-f0-9]{32}$' -or
        $config.Bucket -cnotmatch '^[a-z0-9][a-z0-9-]{1,61}[a-z0-9]$') {
        throw 'Invalid Cloudflare account ID or bucket name.'
    }
    @{
        BF_PHOTOS_ENDPOINT = "https://$($config.Account).r2.cloudflarestorage.com"
        BF_PHOTOS_REGION = 'auto'
        BF_PHOTOS_BUCKET = $config.Bucket
        BF_PHOTOS_ACCESS = ConvertFrom-SecureString $config.Access -AsPlainText
        BF_PHOTOS_SECRET = ConvertFrom-SecureString $config.Secret -AsPlainText
    }
}

if ($Setup) {
    $ErrorActionPreference = 'Stop'
    $runtime = "$PSScriptRoot/../runtime"
    $jar = "$runtime/catalog-service/build/libs/catalog-service.jar"
    if (!(Test-Path -LiteralPath $jar)) { throw 'Run setup-local.cmd first.' }
    # Launcher bootstrap may have skipped extraction for an existing database.
    $libs = "$runtime/team-local-config/.state/libs/catalog-r2"
    [IO.Directory]::CreateDirectory($libs) | Out-Null
    $archive = [IO.Compression.ZipFile]::OpenRead($jar)
    try {
        foreach ($entry in $archive.Entries) {
            if ($entry.FullName -match '^BOOT-INF/lib/[^/]+\.jar$') {
                [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, "$libs/$($entry.Name)", $true)
            }
        }
    } finally { $archive.Dispose() }
    if (!(Test-Path "$libs/s3-*.jar")) { throw 'Catalog SDK missing. Rebuild Catalog first.' }
    $path = Get-PhotoR2Path
    $config = [pscustomobject]@{
        Account = (Read-Host 'Cloudflare Account ID (32 hex digits)').Trim()
        Bucket = (Read-Host 'Private R2 bucket [bf-product-photos-qa]').Trim()
        Access = Read-Host 'R2 Access Key ID' -AsSecureString
        Secret = Read-Host 'R2 Secret Access Key' -AsSecureString
    }
    if (!$config.Bucket) { $config.Bucket = 'bf-product-photos-qa' }
    $settings = Get-PhotoR2Environment $config
    $java = if ($env:JAVA_HOME) { "$env:JAVA_HOME/bin/java.exe" } else { 'java.exe' }
    @($settings.BF_PHOTOS_ENDPOINT, $settings.BF_PHOTOS_BUCKET,
      $settings.BF_PHOTOS_ACCESS, $settings.BF_PHOTOS_SECRET) |
        & $java --class-path "$libs/*" "$PSScriptRoot/PhotoStorageProbe.java"
    if ($LASTEXITCODE) { throw 'R2 check failed. Configuration was not changed.' }
    [IO.Directory]::CreateDirectory((Split-Path $path)) | Out-Null
    $temp = "$path.$([guid]::NewGuid()).tmp"
    $config | Export-Clixml -LiteralPath $temp
    [IO.File]::Move($temp, $path, $true)
    Write-Host 'R2 verified and saved for this Windows user. Restart Catalog with restart-local.cmd catalog --no-browser.'
}
