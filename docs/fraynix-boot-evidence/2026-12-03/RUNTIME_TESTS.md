# Fraynix Runtime Tests

## After Local Fixes

The four modified Java classes and the regression harness compiled in an isolated JDK 21 output directory. Seven JVM invocations passed against that build. The live FraynixBoot process remained on its original build, and its HyperCortex checkpoint digest was unchanged.

| Test | Retest result |
| --- | --- |
| Advance twice from the same baseline | Both copies advanced from cycle 205 to 206. All 65,536 values changed in each copy, and the two resulting state payloads were bit-identical. |
| Restore in a fresh JVM | Cycle 206 and all 65,536 values were restored exactly. The complete checkpoint was byte-identical after the idle process saved on shutdown. |
| Reject the 48-byte fixture | HyperCortex reported a truncated checkpoint and started with zero cycles. Both the explicit save and the shutdown save preserved the rejected file byte for byte. |
| Bind failure and readiness | With a loopback port occupied, AkashicSync reported the bind error to its caller before the daemon started. On a free loopback port, a TCP connection succeeded after start returned. |
| Open, close, and reopen HRM | Both renderer threads exited after their respective windows closed, with zero uncaught exceptions. |

The local changes stage and atomically replace complete HyperCortex checkpoints. They keep the existing binary format and preserve a rejected file so its owner can examine it before moving it aside. AkashicSync now binds before reporting readiness and defaults to loopback TCP 42101. Dreamscape retains TCP 42100. Direct inbound LAN sync is outside the local listener configuration tested here. The HRM loop stops when the canvas loses its display peer.

The GitHub draft contains the evidence and test harness. The production Java files remain in the local Fraynix checkout. AEON Prime's extra checkpoint bytes remain a separate finding from the boot audit.

## Doom Builder Generation

The initial interactive run rejected `builders generate doom` and accepted `builders run doom`. The resulting `fraynix_src/doom.c` and `fraynix_src/maps.c` were 10,545 and 1,748 bytes respectively. The local command fix accepts `builders generate [name]`, preserves the full pipeline when the name is omitted, and uses the same named-builder dispatch as `builders run <name>`.

The isolated `doom-builders` probe passed against the modified Java classes. It verified both spellings, their byte-identical C outputs, the usage shown by `help builders`, and handling of an unknown builder key. Both output files also matched the initial interactive run byte for byte. The original files were unchanged.

The builder reports source generation. The inspected kernel build script compiles `kernel.c` and does not include the Doom source. The Java shell exposes the generator, and no `doom` launch command was found in that shell. A compiled or playable Doom build remains unverified.

## Native FRLM Demo

FrayLLM now generates an 863-byte synthetic model as the C header `llm_demo_model.h`. FrayShell uses that header as the marker to compile its optional native LLM commands. The FRLM v1 loader validates the header, dimensions, vocabulary, exact payload length, and finite weights before replacing the active model. The tokenizer and generator enforce the model's context limit. This test model exists to provide a predictable token sequence for verification.

| Test | Verified result |
| --- | --- |
| Java routing and generator | The routed request and the direct LLM builder command produced byte-identical outputs across all five generated files. |
| Host C smoke test | [The TinyCC probe](frlm_probe.c) produced `OK` from the demo and `hi` after a test weight change. It also checked the context boundary, rejected all 863 prefixes shorter than the complete model, and confirmed that a failed model load preserved the previous model. |
| Freestanding build | Zig 0.15.2 and NASM 2.16.03 compiled, assembled, and linked both the base and demo kernels as ELF32 x86. Each contains its Multiboot header at offset 4,096. |
| Actual guest commands | [The v86 probe](frlm_vm_probe.mjs) booted both ELF files. The base kernel reported `ask hi` as unknown. The demo kernel declined inference before load, loaded the model, and then printed `Fraymus: OK` from `ask hi`. |

```text
fray> ask hi
No native model loaded. Use: load demo
fray> load demo
Loaded FRLM demo model (synthetic test weights).
fray> ask hi
Fraymus: OK
```

The tests ran in temporary directories and preserved the existing generated files. The v86 test loads the Multiboot ELF directly with emulated VGA and keyboard. A GRUB ISO, physical hardware boot, FrayFS model-file loading, and trained model quality remain outside this verification.

### Prompt and Error Handling Retest

Two fresh v86 instances completed the same sequence against the previously linked demo kernel. After loading the demo, the guest rejected the unknown model name `missing` and rejected a 16-character prompt that exceeded the model's context once the start token was counted. The next `ask hi` still returned `OK`, confirming that the previous model remained usable. `ask OK` instead produced no visible token, and the harness verified that the shell returned to its prompt. This matches the synthetic model's immediate end-of-sequence behavior.

### Reproduce the Native Demo

After rebuilding the Java application, run `builders run llm` and `builders run shell` in the same output directory. The generated `compile.sh` enables the native LLM when `llm_demo_model.h` is present. For a comparable Multiboot ELF without packaging an ISO, assemble and link from the generated `fraynix_src` directory.

```sh
nasm -DFRAY_ENABLE_LLM -f elf32 boot.asm -o boot-demo.o
zig cc -target x86-freestanding -std=gnu99 -ffreestanding -mno-sse -O2 \
  -DFRAY_ENABLE_LLM -c kernel.c -o kernel-demo.elf.o
zig ld.lld -m elf_i386 --no-undefined -T linker.ld boot-demo.o kernel-demo.elf.o -o fraynix-demo.bin
```

Run `node frlm_vm_probe.mjs <v86 package directory> <seabios.bin> <vgabios.bin> <fraynix-demo.bin>` with [v86](https://github.com/copy/v86) and its BIOS ROMs. Omit the define in both build commands and pass `base` as the final probe argument to check the baseline shell. For the standalone C checks, run `tcc -I fraynix_src -run frlm_probe.c` from the generator output parent with the probe path adjusted to its actual location.

## External FRLM Boot Module

The native shell now accepts `load module`. FrayShell passes the first Multiboot v1 module to the same FRLM validator used for `load demo`. The additional file is supplied by the bootloader and the kernel stays unchanged between model selections.

| Guest configuration | Verified result |
| --- | --- |
| Demo-enabled kernel without a boot module | `load module` reports that no module was supplied. `load demo` still gives `Fraymus: OK` for `ask hi`. |
| Same kernel with an external 866-byte FRLM fixture | After `load demo`, `ask hi` gives `OK`. After `load module`, the same prompt gives `READY`. |
| Same kernel with the final byte removed from the fixture | `load module` reports failed validation. The previously loaded demo still gives `OK`. |
| Base kernel | Boots without the optional LLM commands. |

The matched kernel SHA-256 before and after the demo-enabled runs confirms that the emulator received the same ELF each time. Both fresh kernel variants compiled, assembled, and linked. The hosted C regression probe passed again. The two fixture files are independently written by [the FRLM fixture script](frlm_module_fixture.mjs). This verifies separately supplied synthetic weights, with trained weights still untested.

To repeat the guest tests, generate a model with `node frlm_module_fixture.mjs external.frlm`, or add `invalid` after the filename to create the truncated variant. Run [the VM probe](frlm_vm_probe.mjs) with mode `module` or `invalid-module`, followed by the path to the matching fixture. The v86 test supplies the file as its Multiboot module through the emulator's initrd input.

For the generated GRUB path, set `FRAY_LLM_MODEL=/path/to/external.frlm` when running `./compile.sh` from the generated source directory. The script stages the input in a fresh ISO directory and the GRUB menu loads it as a module. The shell script passed syntax checking. GRUB ISO creation and a GRUB boot remain unverified.

## LLM Builder Routing and Generation

The prompt `run the llm builder` selected `builders run llm` and reached the registered Java builder. The isolated `llm-builder` probe exercised the prompt through FraynixBoot's natural-language entry point and then ran the direct command. Both produced identical bytes, matching the user's interactive run. The existing files were unchanged.

| Generated file | Bytes |
| --- | ---: |
| `math_kernel.c` | 6,174 |
| `transformer.c` | 9,351 |
| `tokenizer.c` | 2,408 |
| `llm.c` | 7,495 |

At this earlier verification point, the banner was corrected to report source generation and point Java-shell users to `ai <question>`. The kernel build excluded `llm.c`, and the loader read a header and allocated runtime buffers without assigning the transformer weight pointers or initializing the tokenizer vocabulary. The native demo follow-up above tests those paths with synthetic weights.

## Before Local Fixes

The December 3, 2026 follow-up ran the existing Java 21 build against isolated fixtures. The live HyperCortex checkpoint had the same SHA-256 before and after the tests. Every state comparison below uses exact floating-point bit patterns.

| Test | Result | Observation |
| --- | --- | --- |
| Save and restart | Pass | One cycle advanced a copied checkpoint from 205 to 206 and changed 65,536 of 65,536 state values. A separate JVM restored all 65,536 values exactly at cycle 206. Its shutdown save produced the same file bytes. |
| Repeat the same cycle | Pass | A second JVM started from an identical baseline and produced zero state-value differences from the first run. The comparison excluded timing metadata in the 40-byte header. |
| Truncated checkpoint | Fail | A 48-byte copy containing the header and a single state value left the engine reporting 205 cycles. Shutdown wrote a full 524,328-byte file. Its first value matched the original and its second value differed. This confirms that loading can leave a mix of restored and initialized state and subsequently replace the incomplete file with that mix. |
| TCP bind conflict | Reproduced | A temporary loopback listener occupied a free OS-assigned port. Dreamscape propagated `BindException`. AkashicSync's `start()` returned, then its server thread logged the failure while the daemon remained alive. The live services on port 42100 were separate from this test. |
| HRM close and relaunch | Fail | Both windows opened. Closing the first left an uncaught `IllegalStateException: Component must have a valid peer`. Closing the relaunched window gave `IllegalStateException: Buffers have not been created`. The render threads terminated with exceptions. |

The successful restart verifies the complete-file case. The truncated-file result makes validation before assigning live state the highest-priority persistence fix. The bind test explains how startup can print readiness before a server owns a listening socket. The two HRM results reproduce the window lifecycle problem reported at the interactive prompt. No frame-rate or learning performance claims were measured.

## Reproduce the Fixed Build

The [Java test harness](FraynixRuntimeProbe.java) uses the fixed local `Asset-Manager` runtime and its dependencies. Rebuild the local sources before running it. Identify the classpath with the checkout's Gradle task `:Asset-Manager:printClasspath` and assign it to `$fraynixClasspath`. Set `$probeSource` to the Java file above and `$checkpoint` to the local HyperCortex state. Use JDK 21 executables. The commands below leave the fixture in a temporary directory.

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

For the repeatability check, run `cortex-advance` in a fresh directory with a second copy of the original checkpoint. Compare the two output payloads starting at byte 40. For the truncated case, place only the first 48 bytes of the original checkpoint in a separate fixture directory and run `cortex-truncated`. Check that the 48-byte fixture is unchanged after process exit.

Run `FraynixRuntimeProbe port-conflict` and `FraynixRuntimeProbe port-ready` with `-Djava.net.preferIPv4Stack=true` before the class name. The probes use temporary loopback ports and supply no remote peers. Run `FraynixRuntimeProbe hrm` on a desktop session. It opens, closes, and relaunches its own test windows.

Run `java -cp $probeClasspath FraynixRuntimeProbe doom-builders` from an empty fixture directory. It generates the two C files under that directory's `fraynix_src`.

Run `java -cp $probeClasspath FraynixRuntimeProbe llm-builder` from a separate empty fixture directory. It compares the generated sources and model header through both the natural-language route and the direct builder command.
