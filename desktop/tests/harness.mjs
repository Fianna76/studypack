// A tiny test runner: plain node, no dependencies.
process.removeAllListeners('warning');
const tests = [];
export const test = (name, fn) => tests.push([name, fn]);
export async function run(label) {
    let passed = 0;
    for (const [name, fn] of tests) {
        try {
            await fn();
            passed++;
        } catch (e) {
            console.error(`FAIL ${name}\n${e.stack}`);
            process.exitCode = 1;
        }
    }
    console.log(`${passed}/${tests.length} ${label} tests passed`);
}
