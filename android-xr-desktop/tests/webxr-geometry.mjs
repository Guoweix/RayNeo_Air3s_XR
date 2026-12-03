// Usage: node tests/webxr-geometry.mjs baseline|fixed output-dir [framebuffer-scale]
import {execFileSync} from 'node:child_process';
import {mkdirSync, readFileSync, readdirSync} from 'node:fs';
import {join, resolve} from 'node:path';
import {fileURLToPath} from 'node:url';
import assert from 'node:assert/strict';

const [phase, outputDir, scale = '0.5'] = process.argv.slice(2);
assert.ok(phase === 'baseline' || phase === 'fixed');
const serial = process.env.XRDESK_EMULATOR_SERIAL || 'emulator-5554';
assert.ok(serial.startsWith('emulator-'));
const adb = join(process.env.ANDROID_HOME || join(process.env.HOME, 'Android/sdk'), 'platform-tools/adb');
const device = (...args) => execFileSync(adb, ['-s', serial, ...args], {encoding: 'utf8'}).trim();
assert.equal(device('emu', 'avd', 'name').split(/\r?\n/)[0], 'XRDesk_API34');
const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
const until = async (check, label, attempts = 45) => {
    for (let i = 0; i < attempts; i++) {
        const value = await check();
        if (value) return value;
        await wait(500);
    }
    throw Error('Timed out: ' + label);
};
const origin = 'https://webxr-geometry.test';
const url = origin + '/?scale=' + scale;
// Fulfill a third-party HTTPS navigation locally so the normal external WebView
// injection and display bridge are exercised without depending on a public site.
const fixture = readFileSync(new URL('./webxr-geometry.html', import.meta.url)).toString('base64');
function resizeDisplay(width) {
    assert.equal(device('emu', 'multidisplay', 'add', '1', String(width), '1080', '160', '0'), 'OK');
}
device('shell', 'am', 'force-stop', 'com.xrdesk.browser');
device('shell', 'am', 'force-stop', 'com.xrdesk');
resizeDisplay(1920);
device('shell', 'am', 'start', '-W', '-n', 'com.xrdesk.browser/com.xrdesk.BrowserControlsActivity',
    '--es', 'url', origin);
const pid = device('shell', 'pidof', 'com.xrdesk.browser');
const port = device('forward', 'tcp:0', 'localabstract:webview_devtools_remote_' + pid);
let socket;
try {
    const page = await until(async () => {
        try {
            const pages = await (await fetch('http://127.0.0.1:' + port + '/json/list')).json();
            return pages.find(item => item.url.startsWith(origin) || item.url === 'about:blank');
        } catch {
            return null;
        }
    }, 'third-party WebView');
    socket = new WebSocket(page.webSocketDebuggerUrl);
    await new Promise((resolve, reject) => { socket.onopen = resolve; socket.onerror = reject; });
    let nextId = 0;
    const replies = new Map();
    function send(method, params = {}) {
        return new Promise((resolve, reject) => {
            const id = ++nextId;
            replies.set(id, {resolve, reject});
            socket.send(JSON.stringify({id, method, params}));
        });
    }
    socket.onmessage = event => {
        const message = JSON.parse(event.data);
        if (message.method === 'Fetch.requestPaused') {
            send('Fetch.fulfillRequest', {requestId: message.params.requestId, responseCode: 200,
                responseHeaders: [{name: 'Content-Type', value: 'text/html; charset=utf-8'}],
                body: fixture});
        }
        const pending = replies.get(message.id);
        if (!pending) return;
        replies.delete(message.id);
        if (message.error) pending.reject(Error(message.error.message));
        else pending.resolve(message.result);
    };
    const evaluate = async expression => {
        const response = await send('Runtime.evaluate', {expression, returnByValue: true, awaitPromise: true});
        if (response.exceptionDetails) throw Error(response.exceptionDetails.text);
        return response.result.value;
    };
    await send('Fetch.enable', {patterns: [{urlPattern: origin + '/*'}]});
    await send('Page.navigate', {url});
    await until(() => evaluate(`Boolean(document.querySelector('#enter') &&
        typeof navigator.xr?.requestSession === 'function')`), 'injected WebXR API and page entry');
    // Let the initial display attachment and WebView layout settle before entering XR.
    await wait(1500);
    await send('Runtime.evaluate', {expression: "document.querySelector('#enter').click()", userGesture: true});
    await until(async () => {
        const error = await evaluate('window.geometryError');
        if (error) throw Error(error);
        return device('logcat', '--pid=' + pid, '-d', '-s', 'XRDeskWebXR:I')
            .includes('Browser display request stereo=true');
    }, 'actual WebXR display request');
    resizeDisplay(3840);
    const result = await until(async () => {
        const error = await evaluate('window.geometryError');
        if (error) throw Error(error);
        return evaluate('window.geometryResult');
    }, 'stereo geometry frame');
    const capture = resolve(outputDir, phase + '-' + scale);
    mkdirSync(capture, {recursive: true});
    await wait(1500);
    result.canvas = await evaluate("(() => { const canvas = document.querySelector('#output'); "
        + "return [canvas.clientWidth, canvas.clientHeight]; })()");
    console.log(JSON.stringify(result, null, 2));
    assert.equal(device('emu', 'screenrecord', 'screenshot', '--display', '1', capture), 'OK');
    const screenshot = readdirSync(capture).filter(name => name.endsWith('.png')).sort().at(-1);
    assert.ok(screenshot);
    const measure = fileURLToPath(new URL('./webxr-geometry-measure.py', import.meta.url));
    const ratios = execFileSync('python3', [measure, join(capture, screenshot), phase], {encoding: 'utf8'});
    console.log(ratios.trim());
    if (phase === 'fixed') {
        assert.deepEqual(result.canvas, [3840, 1080]);
        assert.equal(result.profile.profileId, 'rayneo-air-3s-pro');
        assert.equal(result.profile.calibrated, false);
        for (const eye of result.eyes) {
            assert.deepEqual(eye.viewport.slice(2), [Math.round(1920 * scale), Math.round(1080 * scale)]);
            assert.ok(Math.abs(eye.fov[0] - 40.61) < 0.1 && Math.abs(eye.fov[1] - 23.51) < 0.1);
        }
    }
    await evaluate('window.exitGeometry()');
    resizeDisplay(1920);
    await until(() => evaluate("document.querySelector('#output').style.position !== 'fixed'"),
        'restored page after ending WebXR');
} finally {
    socket?.close();
    device('forward', '--remove', 'tcp:' + port);
    resizeDisplay(1920);
}
