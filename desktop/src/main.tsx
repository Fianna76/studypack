import { render } from 'preact';
import { Db } from './data/db.ts';
import { Importer } from './data/importer.ts';
import { inspectPdf, setWorkerSrc } from './data/pdf.ts';
import { fetchTransport, Relay, slug, SyncEngine, type Transport } from './data/sync.ts';
import { App } from './ui/app.tsx';

declare const __APP_VERSION__: string;

type TauriGlobal = { core: { invoke<T>(cmd: string, args?: Record<string, unknown>): Promise<T> } };
const tauri = (window as unknown as { __TAURI__?: TauriGlobal }).__TAURI__;

/** In the desktop app the relay is called from Rust (no CORS, follows Google's redirect); in a browser with fetch. */
const transport: Transport = tauri ? (url, body) => tauri.core.invoke<{ status: number; text: string }>('relay_post', { url, body }) : fetchTransport;

async function sample() {
    const names = ['demo.studypack.json', 'DEMO101-circuits-overview.pdf'];
    return Promise.all(names.map(async (name) => ({ name, bytes: await (await fetch(`sample/${name}`)).arrayBuffer() })));
}

async function main() {
    setWorkerSrc(new URL('pdf.worker.mjs', document.baseURI).href);
    // Keep IndexedDB from being cleared under storage pressure (browsers; the desktop webview keeps it anyway).
    void navigator.storage?.persist?.().catch(() => {});
    const db = await Db.open();
    const importer = new Importer(db, inspectPdf);
    const sync = new SyncEngine(db, importer, (c) => new Relay(c.relayUrl, c.token, transport), __APP_VERSION__);
    if (tauri) {
        const name = await tauri.core.invoke<string>('device_name').catch(() => '');
        sync.defaultDevice = slug(name) || 'computer';
    }
    render(
        <App db={db} importer={importer} sync={sync} appVersion={__APP_VERSION__} makeRemote={(url, token) => new Relay(url, token, transport)} sample={sample} />,
        document.getElementById('app')!,
    );
}

main().catch((e) => {
    document.getElementById('app')!.innerHTML = `<p style="padding:2rem;font:16px system-ui">StudyPack could not start: ${String(e?.message ?? e).replace(/</g, '&lt;')}</p>`;
});
