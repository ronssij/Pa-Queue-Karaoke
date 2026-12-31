import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { request } from 'node:http';
import { existsSync, mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { lanAddress, pickAddress } from './server.js';

const PORT = 3999;
const MAC = `http://localhost:${PORT}`;
// Reaching this Mac through its Wi-Fi address looks the same to the server as a phone does.
const PHONE = `http://${lanAddress()}:${PORT}`;
const LINK = 'https://youtu.be/dQw4w9WgXcQ';
const dir = mkdtempSync(join(tmpdir(), 'karaoke-'));
const passcode = 'correct horse';
let server, code;
let admin = '';

async function start() {
  server = spawn(process.execPath, ['server.js'], { env: { ...process.env, PORT, DATA_DIR: dir } });
  const timer = setTimeout(() => server.kill(), 5000);
  let out = '';
  for await (const chunk of server.stdout) {
    out += chunk;
    code = out.match(/TV code:\s+(\d{4})/)?.[1];
    if (code) return clearTimeout(timer);
  }
  throw new Error('server did not start');
}
async function stop() {
  const gone = new Promise((done) => server.once('exit', done));
  server.kill();
  await gone;
}
const cookieOf = (res) => res.headers.getSetCookie().map((c) => c.split(';')[0]).join('; ');
const visit = async (base) => cookieOf(await fetch(base));
const post = (base, path, body, cookie = '') => fetch(base + path, {
  method: 'POST', headers: { 'content-type': 'application/json', cookie }, body: JSON.stringify(body),
});
async function state(base, cookie = '') {
  const res = await fetch(`${base}/events`, { headers: { cookie } });
  const reader = res.body.getReader();
  const { value } = await reader.read();
  await reader.cancel();
  return JSON.parse(new TextDecoder().decode(value).match(/^data: (.*)$/m)[1]);
}

before(start);
after(async () => { await stop(); rmSync(dir, { recursive: true }); });

test('guests queue songs, remove only their own, and cannot control the TV', async () => {
  const ana = await visit(PHONE);
  const ben = await visit(PHONE);
  assert.equal((await post(PHONE, '/songs', { name: 'Ana', link: LINK }, ana)).status, 201);
  assert.equal((await post(PHONE, '/songs', { name: 'Ben', link: LINK }, ben)).status, 201);
  assert.equal((await post(PHONE, '/songs', { name: 'Ben', link: 'nope' }, ben)).status, 400);
  assert.equal((await post(PHONE, '/songs', { name: ' ', link: LINK }, ben)).status, 400);
  assert.equal((await post(PHONE, '/songs', { name: 'Eve', link: LINK })).status, 400);

  const seen = await state(PHONE, ana);
  assert.equal(seen.current.mine, true);
  assert.equal(seen.queue[0].mine, false);
  assert.ok(!JSON.stringify(seen).includes(ana.split('=')[1]), 'secrets stay on the server');

  const bensSong = seen.queue[0].id;
  const remove = (cookie) => fetch(`${PHONE}/songs/${bensSong}`, { method: 'DELETE', headers: { cookie } });
  assert.equal((await remove(ana)).status, 404);
  assert.equal((await post(PHONE, '/next', { id: seen.current.id }, ana)).status, 403);
  assert.equal((await post(MAC, '/next', { id: seen.current.id })).status, 200);
  assert.equal((await state(PHONE)).current.name, 'Ben');
});

test('the queue and a paired TV survive a restart', async () => {
  assert.equal((await post(PHONE, '/pair', { code: 'x' })).status, 403);
  const paired = await post(PHONE, '/pair', { code });
  assert.equal(paired.status, 200);
  const tv = cookieOf(paired);
  await stop();
  await start();
  const { current } = await state(PHONE);
  assert.equal(current.name, 'Ben');
  assert.equal((await post(PHONE, '/next', { id: current.id }, tv)).status, 200);
  assert.equal((await state(PHONE)).current, null);
});

test('songs show their number, which starts again at 1 when the server starts with no songs', async () => {
  await stop();
  await start();
  const ana = await visit(PHONE);
  const reserved = await (await post(PHONE, '/songs', { name: 'Ana', link: LINK }, ana)).json();
  assert.equal(reserved.no, 1);
  const { current } = await state(PHONE);
  assert.equal(current.no, 1);
  await post(MAC, '/next', { id: current.id });
});

test('the server announces itself so the TV app can find it', { skip: process.platform !== 'darwin' }, async () => {
  const lookup = spawn('dns-sd', ['-L', `Local Karaoke ${PORT}`, '_karaoke._tcp', 'local']);
  const timer = setTimeout(() => lookup.kill(), 5000);
  let out = '';
  for await (const chunk of lookup.stdout) {
    out += chunk;
    if (out.includes('can be reached at')) break;
  }
  clearTimeout(timer);
  lookup.kill();
  assert.match(out, new RegExp(`can be reached at \\S+:${PORT}`));
});

const APK = 'tv-app/build/karaoke.apk';
test('another TV can download the TV app', { skip: !existsSync(APK) && 'the TV app is not built' }, async () => {
  const res = await fetch(`${PHONE}/tv.apk`);
  assert.equal(res.status, 200);
  assert.equal(res.headers.get('content-type'), 'application/vnd.android.package-archive');
  assert.match(res.headers.get('content-disposition'), /karaoke\.apk/);
  assert.ok(Buffer.from(await res.arrayBuffer()).equals(readFileSync(APK)));
});

test('phones get the Wi-Fi address on any computer, not a virtual one', () => {
  const v4 = (address, internal = false) => [{ family: 'IPv6', address: 'fe80::1', internal }, { family: 'IPv4', address, internal }];
  const lo = v4('127.0.0.1', true);
  assert.equal(pickAddress({ lo0: lo, en7: v4('10.0.0.4'), en0: v4('192.168.1.5') }), '192.168.1.5');
  assert.equal(pickAddress({ 'vEthernet (WSL)': v4('172.20.0.1'), 'Wi-Fi': v4('192.168.1.6'), lo }), '192.168.1.6');
  assert.equal(pickAddress({ 'VirtualBox Host-Only Network': v4('192.168.56.1'), Ethernet: v4('192.168.1.7') }), '192.168.1.7');
  assert.equal(pickAddress({ 'Wi-Fi': v4('169.254.9.9'), Ethernet: v4('192.168.1.8') }), '192.168.1.8');
  assert.equal(pickAddress({ lo }), 'localhost');
});

test('five wrong codes lock pairing', async () => {
  for (let i = 0; i < 5; i++) assert.equal((await post(PHONE, '/pair', { code: 'x' })).status, 403);
  assert.equal((await post(PHONE, '/pair', { code })).status, 429);
});

test('the admin passcode is chosen on the Mac, then works on any device', async () => {
  const mode = async (base, cookie = '') => {
    const html = await (await fetch(`${base}/admin`, { headers: { cookie } })).text();
    return html.match(/^<body class="(\w+)">/m)?.[1] ?? html.match(/<title>(.*)</)[1];
  };
  assert.equal(await mode(PHONE), 'wait');
  assert.equal(await mode(MAC), 'choose');
  assert.equal((await post(PHONE, '/passcode', { passcode })).status, 403, 'a guest cannot choose it first');
  assert.equal((await post(MAC, '/passcode', { passcode: '12345' })).status, 400);
  assert.equal((await post(MAC, '/passcode', { passcode })).status, 200);
  assert.equal((await post(MAC, '/passcode', { passcode: 'another one' })).status, 403, 'it cannot be replaced');
  assert.ok(!readFileSync(join(dir, 'passcode.json'), 'utf8').includes(passcode));

  // Even this Mac has to enter it.
  assert.equal(await mode(MAC), 'enter');
  assert.equal((await fetch(`${MAC}/code`)).status, 403);
  assert.equal((await post(MAC, '/code', {})).status, 403);

  assert.equal(await mode(PHONE), 'enter');
  assert.equal((await post(PHONE, '/login', { passcode: 'wrong!' })).status, 403);
  assert.equal((await post(PHONE, '/login', {})).status, 403);
  const login = await post(PHONE, '/login', { passcode });
  assert.equal(login.status, 200);
  admin = cookieOf(login);
  await stop();
  await start();
  assert.equal(await mode(PHONE, admin), 'Pa Queue ka? admin', 'still signed in after a restart');
  assert.equal(await mode(PHONE, 'admin=undefined'), 'enter');
});

test('five wrong passcodes lock out that device only', async () => {
  for (let i = 0; i < 5; i++) assert.equal((await post(PHONE, '/login', { passcode: 'x' })).status, 403);
  assert.equal((await post(PHONE, '/login', { passcode })).status, 429);
  assert.equal((await post(MAC, '/login', { passcode })).status, 200);
});

test('an admin can see the TV code, and a new one unlocks pairing', async () => {
  assert.deepEqual(await (await fetch(`${PHONE}/code`, { headers: { cookie: admin } })).json(), { code });
  for (let i = 0; i < 5; i++) await post(PHONE, '/pair', { code: 'x' });
  assert.equal((await post(PHONE, '/pair', { code })).status, 429);
  const fresh = (await (await post(PHONE, '/code', {}, admin)).json()).code;
  assert.match(fresh, /^\d{4}$/);
  assert.notEqual(fresh, code);
  assert.equal((await post(PHONE, '/pair', { code })).status, 403);
  assert.equal((await post(PHONE, '/pair', { code: fresh })).status, 200);
});

test('guests cannot rearrange the queue', async () => {
  const cy = await visit(PHONE);
  for (const name of ['Cy', 'Di', 'Ed']) assert.equal((await post(PHONE, '/songs', { name, link: LINK }, cy)).status, 201);
  const { queue } = await state(PHONE);
  assert.deepEqual(queue.map((s) => s.name), ['Di', 'Ed']);
  assert.equal((await post(PHONE, '/move', { id: queue[1].id, by: -1 }, cy)).status, 403);
  assert.equal((await post(MAC, '/move', { id: queue[1].id, by: -1 })).status, 403);
  assert.equal((await post(PHONE, '/move', { id: queue[1].id, by: 'x' }, admin)).status, 400);
  assert.equal((await post(PHONE, '/move', { id: 'gone', by: -1 }, admin)).status, 404);
  assert.equal((await post(PHONE, '/move', { id: queue[1].id, by: -1 }, admin)).status, 200);
  assert.deepEqual((await state(PHONE)).queue.map((s) => s.name), ['Ed', 'Di']);
});

test('guests cannot clear the queue, and the current song keeps playing', async () => {
  assert.equal((await post(PHONE, '/clear', {})).status, 403);
  const before = await state(PHONE);
  assert.ok(before.queue.length > 0);
  assert.equal((await post(PHONE, '/clear', {}, admin)).status, 200);
  const after = await state(PHONE);
  assert.deepEqual(after.queue, []);
  assert.equal(after.current.id, before.current.id);
});

// fetch() cannot set Host, so use a raw request.
const get = (path, headers) => new Promise((done) => request({ host: 'localhost', port: PORT, path, headers }, (res) => {
  let body = '';
  res.on('data', (chunk) => { body += chunk; }).on('end', () => done({ status: res.statusCode, body }));
}).end());

test('through Lerd, only this Mac counts as this Mac', async () => {
  const tv = async (from) => (await get('/tv', { host: 'local-karaoke.test', 'x-forwarded-for': from })).body.match(/<title>(.*)</)[1];
  assert.equal(await tv('127.0.0.1'), 'Pa Queue ka? TV');
  assert.equal(await tv('192.168.1.50'), 'Connect this TV');
  assert.equal(await tv('192.168.1.50, 127.0.0.1'), 'Connect this TV');
});

test('other websites and oversized requests are refused', async () => {
  assert.equal((await get('/tv', { host: 'evil.com' })).status, 403);
  assert.equal((await get('/tv', { host: 'evil.com.test.evil.com' })).status, 403);
  const plain = await fetch(`${MAC}/next`, { method: 'POST', body: '{}' });
  assert.equal(plain.status, 415);
  assert.equal((await post(PHONE, '/songs', { name: 'x'.repeat(5000) })).status, 413);
});
