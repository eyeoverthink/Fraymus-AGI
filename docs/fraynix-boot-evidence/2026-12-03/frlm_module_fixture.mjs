import assert from "node:assert/strict";
import { writeFile } from "node:fs/promises";

const [output, mode] = process.argv.slice(2);
assert.ok(output && (!mode || mode === "invalid"), "Usage: node frlm_module_fixture.mjs <output.frlm> [invalid]");

const dim = 4;
const hidden = 8;
const heads = 2;
const kvHeads = 1;
const context = 16;
const vocabulary = ["", "", "", "?", "READY", "hi"];
const header = Buffer.alloc(36);
header.write("FRLM", "ascii");
[1, dim, hidden, 1, heads, kvHeads, vocabulary.length, context]
    .forEach((value, index) => header.writeUInt32LE(value, 4 + 4 * index));

const tokens = vocabulary.map((token) => Buffer.concat([Buffer.of(token.length), Buffer.from(token, "ascii")]));
const vector = (x, y) => [x, y, 0, 0];
const kvDim = dim * kvHeads / heads;
const matrixWeights = 2 * dim * dim + 2 * dim * kvDim + 3 * dim * hidden;
const scalars = [
    ...vocabulary.flatMap((_, id) => id === 4 ? vector(0, 1) : vector(1, 0)),
    ...Array(2 * dim).fill(1),
    ...Array(matrixWeights).fill(0),
    ...Array(dim).fill(1),
    ...vocabulary.flatMap((_, id) => vector(id === 4 ? 2 : 0, id === 2 ? 2 : 0)),
];
const weights = Buffer.alloc(4 * scalars.length);
scalars.forEach((value, index) => weights.writeFloatLE(value, 4 * index));
const payload = Buffer.concat([header, ...tokens, weights]);
const fixture = mode === "invalid" ? payload.subarray(0, payload.length - 1) : payload;
await writeFile(output, fixture, { flag: "wx" });
process.stdout.write("Wrote " + fixture.length + " FRLM fixture bytes\n");
