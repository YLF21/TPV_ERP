#requires -Version 5.1
<# Standalone PS5.1/PS7 tests. Explicit known support path required; never searches for artifacts.
Only the manifest and tools/ are copied. No helper, JAR, credential or installer is executed/read.
#>
[CmdletBinding()]
param([Parameter(Mandatory = $true)][string] $SupportDirectory)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$validator = Join-Path $PSScriptRoot 'Test-TpvLabMaintenanceToolset.ps1'
$source = & $validator -BundleDirectory $SupportDirectory -AsObject
if ($source.Status -cne 'OFFLINE_TOOLSET_EVIDENCE_ONLY' -or $source.OperationallyAuthorized -ne $false -or $source.HelperCount -ne 15) {
    throw 'Positive known-support evidence contract failed.'
}
Write-Output 'PASS real reviewed support (explicit path)'
$parent = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')
$testRoot = Join-Path $parent ('tpv-toolset-tests-' + [Guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $testRoot
$links = [Collections.Generic.List[string]]::new()
$failures = [Collections.Generic.List[string]]::new()
$passed = 1
function New-Fixture {
    $fixture = Join-Path $testRoot ([Guid]::NewGuid().ToString('N'))
    $null = New-Item -ItemType Directory -Path (Join-Path $fixture 'tools')
    Copy-Item -LiteralPath (Join-Path $SupportDirectory 'maintenance-tools.sha256.json') -Destination $fixture
    foreach ($name in $source.Helpers.PSObject.Properties.Name) {
        Copy-Item -LiteralPath (Join-Path (Join-Path $SupportDirectory 'tools') $name) -Destination (Join-Path $fixture 'tools')
    }
    return $fixture
}
function Assert-Rejected([string] $Name, [string] $Stage, [scriptblock] $Arrange) {
    $fixture = New-Fixture
    try {
        $inputPath = $fixture
        & $Arrange
        $caught = $null
        try { $null = & $validator -BundleDirectory $inputPath -AsObject } catch { $caught = $_.Exception.Message }
        if ($null -eq $caught -or -not $caught.Contains("[$Stage]")) { throw "Expected [$Stage], received: $caught" }
        $script:passed++
        Write-Output "PASS $Name"
    } catch { $failures.Add("${Name}: $($_.Exception.Message)"); Write-Output "FAIL ${Name}: $($_.Exception.Message)" }
}
try {
    Assert-Rejected 'altered helper is not executed' 'HASH' {
        [IO.File]::WriteAllText((Join-Path $fixture 'tools\Invoke-TpvServerTransfer.ps1'), 'throw "HELPER_EXECUTED"')
    }
    Assert-Rejected 'forged manifest and helper cannot replace root trust' 'MANIFEST' {
        $file = Join-Path $fixture 'tools\Invoke-TpvServerTransfer.ps1'
        [IO.File]::WriteAllText($file, 'throw "HELPER_EXECUTED"')
        $manifestFile = Join-Path $fixture 'maintenance-tools.sha256.json'
        $json = Get-Content -LiteralPath $manifestFile -Raw | ConvertFrom-Json
        $json.'Invoke-TpvServerTransfer.ps1' = (Get-FileHash -LiteralPath $file).Hash
        [IO.File]::WriteAllText($manifestFile, ($json | ConvertTo-Json))
    }
    Assert-Rejected 'manifest whitespace changes rejected' 'MANIFEST' {
        [IO.File]::AppendAllText((Join-Path $fixture 'maintenance-tools.sha256.json'), ' ')
    }
    Assert-Rejected 'extra helper rejected' 'INVENTORY' { [IO.File]::WriteAllText((Join-Path $fixture 'tools\extra.ps1'), 'throw "NO"') }
    Assert-Rejected 'extra hidden helper rejected' 'INVENTORY' {
        $file = Join-Path $fixture 'tools\hidden.ps1'; [IO.File]::WriteAllText($file, 'throw "NO"')
        [IO.File]::SetAttributes($file, [IO.FileAttributes]::Hidden)
    }
    Assert-Rejected 'missing helper rejected' 'INVENTORY' { [IO.File]::Delete((Join-Path $fixture 'tools\TpvServerPorts.psm1')) }
    Assert-Rejected 'directory replacing helper rejected' 'INVENTORY' {
        $file = Join-Path $fixture 'tools\TpvServerPorts.psm1'; [IO.File]::Delete($file); $null = New-Item -ItemType Directory -Path $file
    }
    Assert-Rejected 'extra nested directory rejected' 'INVENTORY' { $null = New-Item -ItemType Directory -Path (Join-Path $fixture 'tools\nested') }
    Assert-Rejected 'manifest hardlink rejected' 'PATH' {
        $null = New-Item -ItemType HardLink -Path (Join-Path $fixture 'manifest-alias') -Target (Join-Path $fixture 'maintenance-tools.sha256.json')
    }
    Assert-Rejected 'helper hardlink rejected' 'PATH' {
        $null = New-Item -ItemType HardLink -Path (Join-Path $fixture 'helper-alias') -Target (Join-Path $fixture 'tools\TpvServerPorts.psm1')
    }
    Assert-Rejected 'tools junction rejected' 'PATH' {
        $toolsPath = Join-Path $fixture 'tools'; $outside = Join-Path $fixture 'outside'
        Move-Item -LiteralPath $toolsPath -Destination $outside
        $links.Add($toolsPath)
        $null = New-Item -ItemType Junction -Path $toolsPath -Target $outside
    }
    Assert-Rejected 'manifest ADS rejected' 'PATH' { Set-Content -LiteralPath (Join-Path $fixture 'maintenance-tools.sha256.json') -Stream 'extra' -Value 'untrusted' }
    Assert-Rejected 'helper ADS rejected' 'PATH' { Set-Content -LiteralPath (Join-Path $fixture 'tools\TpvServerPorts.psm1') -Stream 'extra' -Value 'untrusted' }
    Assert-Rejected 'missing manifest rejected' 'PATH' { [IO.File]::Delete((Join-Path $fixture 'maintenance-tools.sha256.json')) }
    Assert-Rejected 'oversized helper rejected' 'SIZE' { [IO.File]::WriteAllBytes((Join-Path $fixture 'tools\TpvServerPorts.psm1'), (New-Object byte[] 1048577)) }
    # Path substitution uses a separate invocation: scriptblock scope cannot replace the caller variable.
    foreach ($badPath in @('.', '\\localhost\c$\tools', ($testRoot + '\..\other'), ($testRoot + ':extra'))) {
        $caught = $null
        try { $null = & $validator -BundleDirectory $badPath -AsObject } catch { $caught = $_.Exception.Message }
        if ($null -eq $caught -or -not $caught.Contains('[PATH]')) { throw "Path rejection failed: $badPath" }
        $passed++; Write-Output 'PASS out-of-scope/ambiguous input path'
    }
    $fixture = New-Fixture
    [IO.File]::WriteAllText((Join-Path $fixture 'backend.jar'), 'ROOT CONTENT MUST NOT BE READ')
    [IO.File]::WriteAllText((Join-Path $fixture 'unrelated.secret'), 'NOT INSPECTED')
    $deny = [IO.File]::Open((Join-Path $fixture 'unrelated.secret'), [IO.FileMode]::Open, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
    try { $result = & $validator -BundleDirectory $fixture -AsObject } finally { $deny.Dispose() }
    if ($result.HelperCount -ne 15 -or $result.OperationallyAuthorized) { throw 'Scope evidence failed.' }
    $passed++; Write-Output 'PASS root extras are explicitly outside inspection and evidence'
    $junction = Join-Path $testRoot 'root-alias'; $links.Add($junction)
    $null = New-Item -ItemType Junction -Path $junction -Target $fixture
    $caught = $null
    try { $null = & $validator -BundleDirectory $junction -AsObject } catch { $caught = $_.Exception.Message }
    if ($null -eq $caught -or -not $caught.Contains('[PATH]')) { throw 'Root junction accepted.' }
    $passed++; Write-Output 'PASS root junction rejected'
    if ($failures.Count -gt 0) { throw ($failures -join "`n") }
    Write-Output "PASS total=$passed PowerShell=$($PSVersionTable.PSVersion)"
} finally {
    foreach ($link in $links) { if ([IO.Directory]::Exists($link)) { [IO.Directory]::Delete($link) } }
    $resolved = [IO.Path]::GetFullPath($testRoot)
    if ([IO.Path]::GetDirectoryName($resolved) -cne $parent -or [IO.Path]::GetFileName($resolved) -notmatch '^tpv-toolset-tests-[0-9a-f]{32}$') {
        throw 'Unsafe test cleanup target.'
    }
    Remove-Item -LiteralPath $resolved -Recurse -Force
}
