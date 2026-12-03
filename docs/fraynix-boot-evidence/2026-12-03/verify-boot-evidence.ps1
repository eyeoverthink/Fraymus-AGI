[CmdletBinding()]
param(
    [Parameter(Mandatory)] [string] $BootLog,
    [Parameter(Mandatory)] [string] $AssetManager,
    [Parameter(Mandatory)] [string] $BootImage,
    [string] $StatusLog
)

$ErrorActionPreference = 'Stop'

function Read-BinaryPrefix([string] $Path, [int] $Count) {
    $stream = [IO.File]::Open($Path, 'Open', 'Read', 'ReadWrite')
    try {
        $reader = [IO.BinaryReader]::new($stream)
        $bytes = $reader.ReadBytes($Count)
        if ($bytes.Length -ne $Count) { throw "Short read for $Path" }
        return ,$bytes
    } finally {
        $stream.Dispose()
    }
}

function Read-BigEndian([byte[]] $Bytes, [int] $Offset, [string] $Type) {
    $width = if ($Type -eq 'Int32') { 4 } else { 8 }
    [byte[]] $value = $Bytes[$Offset..($Offset + $width - 1)]
    if ([BitConverter]::IsLittleEndian) { [array]::Reverse($value) }
    switch ($Type) {
        Int32  { [BitConverter]::ToInt32($value, 0) }
        Int64  { [BitConverter]::ToInt64($value, 0) }
        Double { [BitConverter]::ToDouble($value, 0) }
    }
}

function Get-ByteCount([string] $Path) {
    (Get-Item -LiteralPath $Path).Length
}

$lines = @(Get-Content -LiteralPath $BootLog -Encoding UTF8)
$logText = $lines -join "`n"
$cortexLog = [regex]::Match($logText, 'Cortex:\s+(\d+) nodes, (\d+) cycles')
$primeLog = [regex]::Match($logText, 'Restored AEON PRIME \(cycle (\d+), (\d+)D')
$blocksLog = [regex]::Match($logText, 'Restored (\d+) knowledge blocks \((\d+) categories\)')
$elapsedLog = [regex]::Match($logText, 'Boot: (\d+)\s*ms')
if (-not ($cortexLog.Success -and $primeLog.Success -and $blocksLog.Success -and $elapsedLog.Success)) {
    throw 'The capture is missing a boot timing, restore, or cortex status line.'
}

$cortexPath = Join-Path $AssetManager '.akashic/cortex_state.dat'
$cortex = Read-BinaryPrefix $cortexPath 40
$nodes = Read-BigEndian $cortex 0 Int32
$dims = Read-BigEndian $cortex 4 Int32
$cortexCycles = Read-BigEndian $cortex 8 Int32
$cortexBytes = Get-ByteCount $cortexPath
$cortexExpected = 40L + $nodes * [long] $dims * 8

$primePath = Join-Path $AssetManager 'genesis_vault/hypercortex.aeon'
$prime = Read-BinaryPrefix $primePath 20
$primeCycles = Read-BigEndian $prime 0 Int32
$primeTime = Read-BigEndian $prime 4 Double
$primeDims = Read-BigEndian $prime 12 Int32
$axiomBytes = Read-BigEndian $prime 16 Int32
if ($axiomBytes -lt 0 -or $axiomBytes -gt 4096 -or $primeDims -lt 1 -or $primeDims -gt 5) {
    throw 'AEON Prime checkpoint header is invalid or uses an unsupported schema.'
}
$primeWithAxiom = Read-BinaryPrefix $primePath (20 + $axiomBytes)
$axiom = [Text.Encoding]::UTF8.GetString($primeWithAxiom, 20, $axiomBytes)
$primeBytes = Get-ByteCount $primePath
$primeExpected = 20L + $axiomBytes + [long][Math]::Pow(8, $primeDims) * 32 * 2 * 8 + 32 * 32 * 8

$weightsPath = Join-Path $AssetManager 'genesis_vault/aeon_cortex.sys'
$weightsBytes = Get-ByteCount $weightsPath
$weightsExpected = 8192L * 8192 * 4
$weightsPrefix = Read-BinaryPrefix $weightsPath 4096
$weightsHaveDataInSample = [bool] ($weightsPrefix | Where-Object { $_ -ne 0 } | Select-Object -First 1)

$serializedFiles = @('blocks.dat','chain.dat','index.dat','stats.dat')
$javaHeaders = @($serializedFiles | Where-Object {
    [BitConverter]::ToString((Read-BinaryPrefix (Join-Path $AssetManager ".akashic/$_") 4)) -eq 'AC-ED-00-05'
}).Count
$stats = Read-BinaryPrefix (Join-Path $AssetManager '.akashic/stats.dat') 51
# Check the fixed Java long-array envelope before interpreting the three counters.
if ([BitConverter]::ToString($stats, 0, 27) -ne 'AC-ED-00-05-75-72-00-02-5B-4A-78-20-04-B5-12-B1-75-93-02-00-00-78-70-00-00-00-03') {
    throw 'Akashic stats are not stored as the expected serialized long array.'
}

$imageBytes = Get-ByteCount $BootImage
$sector = Read-BinaryPrefix $BootImage 512
$signature = [BitConverter]::ToString($sector, 510, 2)
$bootBanner = [Text.Encoding]::ASCII.GetString($sector) -match 'FRAYNIX v17\.0 - BARE METAL AWAKE\.'
$paddingIsZero = -not ($sector[63..509] | Where-Object { $_ -ne 0 } | Select-Object -First 1)

$checks = [ordered] @{
    promptInCapture = $logText -match '(?m)^fraynix>\s*$'
    hyperCortexHeaderAndSize = $nodes -eq 4096 -and $dims -eq 16 -and $cortexBytes -eq $cortexExpected
    hyperCortexMatchesCapture = $nodes -eq [int] $cortexLog.Groups[1].Value -and $cortexCycles -eq [int] $cortexLog.Groups[2].Value
    aeonPrimeHeaderAndSize = $primeBytes -eq $primeExpected -and $axiomBytes -gt 0
    aeonPrimeMatchesCapture = $primeCycles -eq [int] $primeLog.Groups[1].Value -and $primeDims -eq [int] $primeLog.Groups[2].Value
    singularityMatrixShapeAndNonzeroSample = $weightsBytes -eq $weightsExpected -and $weightsHaveDataInSample
    akashicSerializationHeaders = $javaHeaders -eq $serializedFiles.Count
    genesisBootSectorShape = $imageBytes -eq 512 -and $signature -eq '55-AA' -and $bootBanner -and $paddingIsZero
}

$statusCapture = $null
if ($StatusLog) {
    $statusLines = @(Get-Content -LiteralPath $StatusLog -Encoding UTF8)
    $statusText = $statusLines -join "`n"
    $cycleMatches = [regex]::Matches($statusText, '(?m)^\s+Cycles:\s+(\d+)\s*$')
    $tickMatch = [regex]::Match($statusText, '(?m)^\s+Total Ticks:\s+(\d+)\s*$')
    $indexedMatch = [regex]::Match($statusText, 'Total Blocks:\s+(\d+)')
    $chainMatch = [regex]::Match($statusText, 'Chain Length:\s+(\d+)')
    if ($cycleMatches.Count -ne 2 -or -not ($tickMatch.Success -and $indexedMatch.Success -and $chainMatch.Success)) {
        throw 'The status capture is missing expected engine or Akashic counters.'
    }
    $statusCortexCycles = [int] $cycleMatches[0].Groups[1].Value
    $statusPrimeCycles = [int] $cycleMatches[1].Groups[1].Value
    $statusBlocks = [int] $indexedMatch.Groups[1].Value
    $statusChain = [long] $chainMatch.Groups[1].Value
    $checks.statusReturnedToPrompt = $statusText -match '(?m)^fraynix> status\s*$' -and $statusText -match '(?m)^fraynix>\s*$'
    $checks.statusMatchesCheckpointCycles = $statusCortexCycles -eq $cortexCycles -and $statusPrimeCycles -eq $primeCycles
    $checks.statusMatchesKnowledgeBlockAndChainCounters =
        $statusBlocks -eq [int] $blocksLog.Groups[1].Value -and $statusChain -eq (Read-BigEndian $stats 43 Int64)
    $statusCapture = [ordered] @{
        lines = $statusLines.Count
        sha256 = (Get-FileHash -LiteralPath $StatusLog -Algorithm SHA256).Hash.ToLowerInvariant()
        gravityTicks = [int] $tickMatch.Groups[1].Value
        cortexCycles = $statusCortexCycles
        primeCycles = $statusPrimeCycles
        indexedBlocks = $statusBlocks
        chainEntries = $statusChain
    }
}

[ordered] @{
    capture = [ordered] @{
        lines = $lines.Count
        sha256 = (Get-FileHash -LiteralPath $BootLog -Algorithm SHA256).Hash.ToLowerInvariant()
        reportedBootMilliseconds = [int] $elapsedLog.Groups[1].Value
        reportedKnowledgeBlocks = [int] $blocksLog.Groups[1].Value
        reportedKnowledgeCategories = [int] $blocksLog.Groups[2].Value
        akashicSyncBindFailure = $logText -match '(?m)^\[AKASHIC-SYNC\] Server failed'
    }
    statusCapture = $statusCapture
    hyperCortex = @{ nodes = $nodes; stateDimensions = $dims; cycles = $cortexCycles; bytes = $cortexBytes }
    aeonPrime = @{ cycles = $primeCycles; dimensions = $primeDims; simulatedTime = $primeTime; axiom = $axiom; bytes = $primeBytes; expectedBytes = $primeExpected; trailingBytes = $primeBytes - $primeExpected }
    singularity = @{ dimensions = 8192; bytes = $weightsBytes; sampledBytes = $weightsPrefix.Length }
    akashic = @{ javaSerializationHeaders = $javaHeaders; blocksAddedCounter = (Read-BigEndian $stats 27 Int64); chainLengthCounter = (Read-BigEndian $stats 43 Int64) }
    bootImage = @{ bytes = $imageBytes; signature = $signature }
    checks = $checks
} | ConvertTo-Json -Depth 4

if ($checks.Values -contains $false) { exit 1 }
