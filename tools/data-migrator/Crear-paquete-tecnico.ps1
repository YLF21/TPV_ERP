[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
# Build output only. Never package a profile, a source file, a database dump or QA evidence.
$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$packageDir = (Resolve-Path -LiteralPath (Join-Path $repo 'frontend/output/technician/migration/win-unpacked')).Path
$resources = Join-Path $packageDir 'resources'
foreach ($entry in @('Migración de datos.exe','resources/app.asar','resources/engine/migracion-datos.jar','resources/runtime/bin/java.exe')) {
    if (-not (Test-Path -LiteralPath (Join-Path $packageDir $entry) -PathType Leaf)) { throw "Falta un componente del paquete técnico: $entry" }
}
$files = @(Get-ChildItem -LiteralPath $packageDir -File -Recurse -Force)
if ($files | Where-Object { $_.Extension -in @('.BHB','.dump','.pem','.pfx','.env','.log') -or $_.Name -like '.env*' }) {
    throw 'Se detectó material no distribuible en la carpeta de la herramienta.'
}
if (Get-ChildItem -LiteralPath $packageDir -Recurse -Force -Attributes ReparsePoint) { throw 'No se empaquetan enlaces de otros directorios.' }
$archiveHash = (Get-FileHash -LiteralPath (Join-Path $resources 'app.asar')).Hash
$engineHash = (Get-FileHash -LiteralPath (Join-Path $resources 'engine/migracion-datos.jar')).Hash
if ($engineHash -ne (Get-FileHash -LiteralPath (Join-Path $PSScriptRoot 'target/migracion-datos.jar')).Hash) { throw 'El motor del paquete no coincide con la compilación.' }
$zipPath = Join-Path (Split-Path $packageDir -Parent) ("Migracion-de-datos-V309-{0}-{1}.zip" -f $archiveHash.Substring(0,8),$engineHash.Substring(0,8))
if (Test-Path -LiteralPath $zipPath) { throw 'El ZIP ya existe; no se sobrescribe.' }
Add-Type -AssemblyName System.IO.Compression.FileSystem
[IO.Compression.ZipFile]::CreateFromDirectory($packageDir,$zipPath,[IO.Compression.CompressionLevel]::Fastest,$false)
$zip = [IO.Compression.ZipFile]::OpenRead($zipPath)
try {
    $entries = @($zip.Entries | Where-Object { $_.Name })
    if ($entries.Count -ne $files.Count) { throw 'Recuento de archivos del ZIP incorrecto.' }
    foreach ($pair in @(@('resources/app.asar',$archiveHash),@('resources/engine/migracion-datos.jar',$engineHash))) {
        $entry = $entries | Where-Object { $_.FullName.Replace('\','/') -ceq $pair[0] }
        if (-not $entry) { throw 'Recurso ausente del ZIP.' }
        $stream = $entry.Open()
        try { if ((Get-FileHash -InputStream $stream).Hash -ne $pair[1]) { throw 'Huella de recurso incorrecta en el ZIP.' } }
        finally { $stream.Dispose() }
    }
} finally { $zip.Dispose() }
[pscustomobject]@{ Paquete=$zipPath; SHA256=(Get-FileHash -LiteralPath $zipPath).Hash; Archivos=$files.Count }
