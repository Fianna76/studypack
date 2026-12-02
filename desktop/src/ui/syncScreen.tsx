import { useEffect, useState } from 'preact/hooks';
import { describe, isActive, slug, type SyncConfig } from '../data/sync.ts';
import { Icon, TopBar, useDbQuery, useKeys, useServices } from './common.tsx';

type Form = { relayUrl: string; token: string; deviceName: string; enabled: boolean };

/** Drive sync settings: the relay URL and token (kept on this computer only), device name, on/off, status. */
export function SyncScreen({ makeRemote, running }: { makeRemote: (url: string, token: string) => { ping(): Promise<string> }; running: boolean }) {
    const s = useServices();
    const saved = useDbQuery(() => s.sync.config());
    const problems = useDbQuery((db) => db.syncFiles().then((rows) => rows.filter((r) => r.lastError).sort((a, b) => a.name.localeCompare(b.name))));
    const [form, setForm] = useState<Form | null>(null);
    const [showToken, setShowToken] = useState(false);
    const [test, setTest] = useState<{ state: 'running' } | { state: 'ok'; folder: string } | { state: 'failed'; message: string } | null>(null);
    useKeys((e) => e.key === 'Escape' && s.back(), []);
    useEffect(() => {
        if (saved && !form) setForm({ relayUrl: saved.relayUrl, token: saved.token, deviceName: saved.deviceName, enabled: saved.enabled });
    }, [saved]);
    if (!saved || !form) return <div class="screen" />;

    const edit = (change: Partial<Form>) => {
        setForm({ ...form, ...change });
        setTest(null);
    };
    const urlWrong = !!form.relayUrl.trim() && !form.relayUrl.trim().startsWith('https://');
    const dirty = form.relayUrl !== saved.relayUrl || form.token !== saved.token || form.deviceName !== saved.deviceName || form.enabled !== saved.enabled;
    const save = async () => {
        const deviceName = slug(form.deviceName) || 'computer';
        await s.sync.saveConfig({ relayUrl: form.relayUrl.trim(), token: form.token.trim(), deviceName, enabled: form.enabled });
        setForm({ ...form, deviceName, relayUrl: form.relayUrl.trim(), token: form.token.trim() });
        if (form.enabled) s.requestSync();
    };
    const runTest = async () => {
        setTest({ state: 'running' });
        try {
            setTest({ state: 'ok', folder: await makeRemote(form.relayUrl.trim(), form.token.trim()).ping() });
        } catch (e) {
            setTest({ state: 'failed', message: describe(e) });
        }
    };
    const status = (c: SyncConfig) =>
        running ? 'Syncing…' : c.lastSyncAt ? `Last sync ${new Date(c.lastSyncAt).toLocaleString()}: ${c.lastResult ?? ''}` : 'Not synced yet.';

    return (
        <div class="screen">
            <TopBar title="Drive sync" onBack={s.back} />
            <main class="content narrow">
                <p>
                    Keeps StudyPack in step with a Google Drive folder through its relay. Packs and notes PDFs put in the folder's <code>packs/</code> appear
                    by themselves, and your progress is saved to the folder. Packs removed from Drive stay here.
                </p>
                <label class="field">
                    <span>Relay URL</span>
                    <input
                        type="url"
                        placeholder="https://script.google.com/macros/s/…/exec"
                        value={form.relayUrl}
                        onInput={(e) => edit({ relayUrl: (e.target as HTMLInputElement).value })}
                        aria-invalid={urlWrong}
                        spellcheck={false}
                    />
                    {urlWrong ? <small class="error">The relay URL starts with https:// and ends in /exec.</small> : null}
                </label>
                <label class="field">
                    <span>Token</span>
                    <span class="row">
                        <input
                            class="grow"
                            type={(showToken ? 'text' : 'password') as 'text'}
                            value={form.token}
                            onInput={(e) => edit({ token: (e.target as HTMLInputElement).value })}
                            spellcheck={false}
                            autoComplete="off"
                        />
                        <button type="button" class="text-btn" onClick={() => setShowToken(!showToken)}>
                            {showToken ? 'Hide' : 'Show'}
                        </button>
                    </span>
                </label>
                <label class="field">
                    <span>Device name</span>
                    <input value={form.deviceName} onInput={(e) => edit({ deviceName: (e.target as HTMLInputElement).value })} spellcheck={false} />
                    <small class="dim">Progress is saved to devices/{slug(form.deviceName) || '…'}/progress.json</small>
                </label>
                <label class="switch-row">
                    <span class="grow">
                        <strong>Sync automatically</strong>
                        <span class="dim small block">When StudyPack opens, every hour while it is open, and after each quiz.</span>
                    </span>
                    <input type="checkbox" role="switch" checked={form.enabled} onChange={(e) => edit({ enabled: (e.target as HTMLInputElement).checked })} />
                </label>
                <div class="row">
                    <button class="filled-btn" disabled={!dirty || urlWrong} onClick={save}>
                        Save
                    </button>
                    <button class="tonal-btn" disabled={!form.relayUrl.trim() || !form.token.trim() || urlWrong || test?.state === 'running'} onClick={runTest}>
                        Test connection
                    </button>
                    {test?.state === 'running' ? <span class="dim">Testing…</span> : null}
                    {test?.state === 'ok' ? <span class="right-text">Connected to {test.folder}</span> : null}
                    {test?.state === 'failed' ? <span class="error">{test.message}</span> : null}
                </div>
                <h3 class="section-title">Status</h3>
                <p class={saved.lastFailed && !running ? 'error' : ''}>{status(saved)}</p>
                {!isActive(saved) ? <p class="dim small">Fill in the relay URL and token, switch on Sync automatically and save.</p> : null}
                <button class="filled-btn" disabled={!isActive(saved) || running} onClick={s.requestSync}>
                    <Icon name="sync" /> Sync now
                </button>
                {problems?.length ? (
                    <>
                        <h3 class="section-title">Files not imported</h3>
                        {problems.map((p) => (
                            <div class="card list-item" key={p.driveFileId}>
                                <div class="grow">
                                    <h4>{p.name}</h4>
                                    <p class={p.waiting ? 'dim small' : 'error small'}>{p.lastError}</p>
                                </div>
                            </div>
                        ))}
                    </>
                ) : null}
                <p class="dim small">
                    The URL and token are kept on this computer only. The relay is a Google Apps Script web app that the folder's owner deploys; see
                    docs/DRIVE_SYNC.md in the StudyPack repository.
                </p>
            </main>
        </div>
    );
}
