// Line-based fixture for local Android/JVM contract verification. This process never binds a network port.
import { createInterface } from "node:readline";
import { createSandboxTaskDraftAdapter } from "./task-drafts-mcp.mjs";
import { createFixtureDatabase } from "./test-sqlite.mjs";

const [device, start] = process.argv.slice(2);
const origin = "https://projectbeta-auth-sandbox.shortdune10.chatgpt.site";
const owner = "synthetic-owner";
const siteProof = "Bearer synthetic-site-fixture";
const deviceProof = "synthetic-device-fixture";
if (!device || !Number.isSafeInteger(Number(start))) throw Error("invalid synthetic fixture arguments");
let at = Number(start);
const { sqlite, db } = createFixtureDatabase();

const adapter = createSandboxTaskDraftAdapter({
    db, clock: () => at, canTargetDevice: async (scope, id) => scope === owner && id === device,
    authorizeMcp: async () => owner,
    authorizeDevice: async (request) =>
        request.headers.get("OAI-Sites-Authorization") === siteProof &&
        request.headers.get("X-ProjectBeta-Device") === deviceProof &&
        !request.headers.has("Cookie") && !request.headers.has("Authorization") ? { owner, device } : null,
});

const input = createInterface({ input: process.stdin, crlfDelay: Infinity });
for await (const line of input) {
    try {
        const call = JSON.parse(line);
        let result;
        if (call.kind === "mcp") {
            const mcp = await adapter.mcpCall(new Request(origin + "/mcp", { method: "POST" }), call.name, call.args);
            result = JSON.parse(mcp.content[0].text);
        } else if (call.kind === "http") {
            const path = new URL(call.path, origin);
            if (path.origin !== origin) throw Error("unexpected synthetic origin");
            const request = new Request(path, { method: "POST", headers: call.headers, body: JSON.stringify(call.body) });
            const response = await adapter.deviceFetch(request);
            result = { status: response.status, body: await response.json() };
        } else if (call.kind === "clock") {
            if (!Number.isSafeInteger(call.at) || call.at < at) throw Error("invalid synthetic clock");
            at = call.at;
            result = { ok: true };
        } else {
            throw Error("unexpected fixture message");
        }
        process.stdout.write(JSON.stringify(result) + "\n");
    } catch {
        process.stdout.write('{"fixture_error":true}\n');
    }
}
sqlite.close();
