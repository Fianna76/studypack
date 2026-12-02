import qrcode from 'qrcode-generator';

/** An SVG path (one unit per module, with a 4-module quiet zone) of a QR code for `text`, and its size. */
export function qrPath(text: string): { d: string; size: number } {
    const qr = qrcode(0, 'M');
    qr.addData(text);
    qr.make();
    const n = qr.getModuleCount();
    let d = '';
    for (let r = 0; r < n; r++) for (let c = 0; c < n; c++) if (qr.isDark(r, c)) d += `M${c + 4} ${r + 4}h1v1h-1z`;
    return { d, size: n + 8 };
}
