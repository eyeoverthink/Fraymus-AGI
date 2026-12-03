# Fraynix Runtime Tests

The December 3, 2026 follow-up ran the existing Java 21 build against isolated fixtures. The live HyperCortex checkpoint had the same SHA-256 before and after the tests. Every state comparison below uses exact floating-point bit patterns.

| Test | Result | Observation |
| --- | --- | --- |
| Save and restart | Pass | One cycle advanced a copied checkpoint from 205 to 206 and changed 65,536 of 65,536 state values. A separate JVM restored all 65,536 values exactly at cycle 206. Its shutdown save produced the same file bytes. |
| Repeat the same cycle | Pass | A second JVM started from an identical baseline and produced zero state-value differences from the first run. The comparison excluded timing metadata in the 40-byte header. |
| Truncated checkpoint | Fail | A 48-byte copy containing the header and a single state value left the engine reporting 205 cycles. Shutdown wrote a full 524,328-byte file. Its first value matched the original and its second value differed. This confirms that loading can leave a mix of restored and initialized state and subsequently replace the incomplete file with that mix. |
| TCP bind conflict | Reproduced | A temporary loopback listener occupied a free OS-assigned port. Dreamscape propagated `BindException`. AkashicSync's `start()` returned, then its server thread logged the failure while the daemon remained alive. The live services on port 42100 were separate from this test. |
| HRM close and relaunch | Fail | Both windows opened. Closing the first left an uncaught `IllegalStateException: Component must have a valid peer`. Closing the relaunched window gave `IllegalStateException: Buffers have not been created`. The render threads terminated with exceptions. |

The successful restart verifies the complete-file case. The truncated-file result makes validation before assigning live state the highest-priority persistence fix. The bind test explains how startup can print readiness before a server owns a listening socket. The two HRM results reproduce the window lifecycle problem reported at the interactive prompt. No frame-rate or learning performance claims were measured.

## Reproduce

The [Java test harness](FraynixRuntimeProbe.java) uses the local compiled `Asset-Manager` runtime and its dependencies. Identify the classpath with the checkout's Gradle task `:Asset-Manager:printClasspath` and assign it to `$fraynixClasspath`. Set `$probeSource` to the Java file above and `$checkpoint` to the local HyperCortex state. Use JDK 21 executables. The commands below leave the fixture in a temporary directory.

```powershell
$fixture = Join-Path ([IO.Path]::GetTempPath()) ("fraynix-test-" + [guid]::NewGuid())
$classes = Join-Path $fixture "classes"
$null = New-Item -ItemType Directory -Path $classes, "$fixture/roundtrip/.akashic"
Copy-Item -LiteralPath $checkpoint -Destination "$fixture/roundtrip/.akashic/cortex_state.dat"
javac -cp $fraynixClasspath -d $classes $probeSource
if ($LASTEXITCODE -ne 0) { throw "Probe compilation failed" }
$probeClasspath = $classes + [IO.Path]::PathSeparator + $fraynixClasspath
Push-Location "$fixture/roundtrip"
try {
    java -Xmx768m -cp $probeClasspath FraynixRuntimeProbe cortex-advance
    if ($LASTEXITCODE -ne 0) { throw "Advance failed" }
    java -Xmx768m -cp $probeClasspath FraynixRuntimeProbe cortex-restore
    if ($LASTEXITCODE -ne 0) { throw "Restore failed" }
} finally {
    Pop-Location
}
```

For the repeatability check, run `cortex-advance` in a fresh directory with a second copy of the original checkpoint. Compare the two output payloads starting at byte 40. For the truncated case, place only the first 48 bytes of the original checkpoint in a separate fixture directory and run `cortex-truncated`. The probe's shutdown hook writes a replacement checkpoint in that directory.

Run `FraynixRuntimeProbe port-conflict` with `-Djava.net.preferIPv4Stack=true` before the class name. The probe reserves a temporary loopback port and supplies no remote peers. Run `FraynixRuntimeProbe hrm` on a desktop session. It opens, closes, and relaunches its own test windows.
