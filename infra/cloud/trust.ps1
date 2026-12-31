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
