import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { resolve } from "node:path";
import { pathToFileURL } from "node:url";

const [packageRoot, biosPath, vgaBiosPath, kernelPath, mode = "demo"] = process.argv.slice(2);
assert.ok(packageRoot && biosPath && vgaBiosPath && kernelPath,
    "Usage: node frlm_vm_probe.mjs <v86 package> <seabios.bin> <vgabios.bin> <kernel.elf> [demo|base]");
assert.ok(mode === "demo" || mode === "base", "Expected demo or base");

const build = resolve(packageRoot, "build");
const { V86 } = await import(pathToFileURL(resolve(build, "libv86.mjs")));
const image = async (file) => ({ buffer: Uint8Array.from(await readFile(file)).buffer });
const guest = new V86({
    wasm_path: resolve(build, "v86.wasm"),
    bios: await image(biosPath),
    vga_bios: await image(vgaBiosPath),
    multiboot: await image(kernelPath),
    memory_size: 32 * 1024 * 1024,
    screen: {},
    autostart: true,
});

const expect = async (expected) => {
    assert.ok(await guest.wait_until_vga_screen_contains(expected, { timeout_msec: 8_000 }),
        "Guest console did not show " + expected);
};
const command = async (input, expected, description = expected) => {
    guest.keyboard_send_text(input + "\n");
    await expect(expected);
    process.stdout.write("fray> " + input + "\n" + description + "\n");
};

await new Promise((resolve, reject) => {
    const timeout = setTimeout(() => reject(new Error("Emulator initialization timed out")), 8_000);
    guest.add_listener("emulator-ready", () => {
        clearTimeout(timeout);
        resolve();
    });
});

try {
    await expect("fray>");
    if (mode === "base") {
        await command("ask hi", "  Unknown command: ask hi");
    } else {
        await command("ask hi", "No native model loaded. Use: load demo");
        await command("load demo", "Loaded FRLM demo model (synthetic test weights).");
        await command("load missing", "Available embedded model: demo. Usage: load demo");
        await command("ask xxxxxxxxxxxxxxxx", "Prompt exceeds the native model context.");
        await command("ask hi", "Fraymus: OK");
        await command("ask OK", [/^Fraymus:$/, /^$/, /^fray>$/],
            "Fraymus: (end of sequence, no visible token; prompt returned)");
    }
} finally {
    await guest.destroy();
}
