// A TV has no easy way to type a passcode, so it is chosen on a phone with a code only the TV shows.
// Run with tv-app/test.sh.
import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { lanAddress } from '../../server.js';

const JAVA = process.env.KARAOKE_JAVA;
const skip = !JAVA && 'run tv-app/test.sh';
const PORT = 3998;
const TV = `http://localhost:${PORT}`;
const PHONE = `http://${lanAddress()}:${PORT}`;
const passcode = 'sing it loud';
let dir, server;

// What the TV app does when it is reopened, left, returned to or switched off and on, without a remote.
async function tell(command) {
  const answer = once(server.stdout, 'data');
  server.stdin.write(`${command}\n`);
  return String((await answer)[0]);
}
const post = (base, path, body) => fetch(base + path, {
  method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body),
});
async function state(base) {
  const reader = (await fetch(`${base}/events`)).body.getReader();
  const { value } = await reader.read();
  await reader.cancel();
  return JSON.parse(new TextDecoder().decode(value).match(/^data: (.*)$/m)[1]);
}
const adminPage = async () => (await (await fetch(`${PHONE}/admin`)).text()).match(/<body class="(.*?)">/)?.[1];

before(async () => {
  if (skip) return;
  dir = mkdtempSync(join(tmpdir(), 'karaoke-'));
  server = spawn('java', ['-cp', JAVA, 'local.karaoke.tv.ServeOnMac'], { env: { ...process.env, PORT, DATA_DIR: dir } });
  await once(server.stdout, 'data');
});
after(async () => {
  if (skip) return;
  server.kill();
  await once(server, 'exit');
  rmSync(dir, { recursive: true });
});

test('only the TV shows the setup code', { skip }, async () => {
  assert.match((await state(TV)).setup, /^\d{4}$/);
  assert.equal('setup' in await state(PHONE), false);
  assert.equal((await fetch(`${TV}/setup.svg`)).status, 200);
  assert.equal((await fetch(`${PHONE}/setup.svg`)).status, 404);
  const { setupAsked } = await state(TV);
  assert.equal(await adminPage(), 'choose setup');
  assert.equal((await state(TV)).setupAsked, setupAsked + 1, 'the TV shows the code when a phone asks');
});

test('five wrong setup codes lock setup until karaoke is reopened on the TV', { skip }, async () => {
  const code = (await state(TV)).setup;
  const wrong = code === '0000' ? '1111' : '0000';
  assert.equal((await post(PHONE, '/passcode', { passcode })).status, 403);
  const guesses = await Promise.all(Array.from({ length: 9 }, () => post(PHONE, '/passcode', { passcode, code: wrong })));
  assert.deepEqual(guesses.map((res) => res.status).sort(), [...Array(4).fill(403), ...Array(5).fill(429)]);
  assert.equal((await post(PHONE, '/passcode', { passcode, code })).status, 429);
  assert.equal((await state(TV)).setup, '');
  assert.equal((await fetch(`${TV}/setup.svg`)).status, 404);
  await tell('reopen');
  assert.match((await state(TV)).setup, /^\d{4}$/);
});

test('a phone with the code chooses the passcode, once', { skip }, async () => {
  const code = (await state(TV)).setup;
  await tell('reopen');
  assert.equal((await state(TV)).setup, code, 'reopening keeps a code that still works');
  const short = await post(PHONE, '/passcode', { passcode: '12345', code });
  assert.equal(short.status, 400, 'a short passcode can be corrected');
  const both = await Promise.all([post(PHONE, '/passcode', { passcode, code }), post(PHONE, '/passcode', { passcode, code })]);
  assert.deepEqual(both.map((res) => res.status).sort(), [200, 403]);
  const cookie = both.find((res) => res.ok).headers.getSetCookie()[0].split(';')[0];
  assert.equal((await fetch(`${PHONE}/code`, { headers: { cookie } })).status, 200, 'that phone is signed in');
  assert.equal('setup' in await state(TV), false);
  assert.equal(await adminPage(), 'enter');
  assert.equal((await post(PHONE, '/passcode', { passcode: 'another one', code })).status, 403);
  assert.equal((await post(PHONE, '/login', { passcode })).status, 200);
});

test('karaoke can be switched off and on again while phones are connected', { skip }, async () => {
  const reader = (await fetch(`${PHONE}/events`)).body.getReader();
  await reader.read();
  await tell('restart');
  await (async () => { while (!(await reader.read()).done); })().catch(() => {}); // the connection was closed
  assert.equal('setup' in await state(TV), false, 'the passcode is still set');
  assert.equal((await post(PHONE, '/login', { passcode })).status, 200);
});

test('leaving the TV app lets phones go, and returning goes on with the same evening', { skip }, async () => {
  const song = { link: 'https://youtu.be/6_UR908GGfU', name: 'Ana' };
  const { headers } = await fetch(`${PHONE}/`);
  const cookie = headers.getSetCookie()[0].split(';')[0];
  const added = await fetch(`${PHONE}/songs`, { method: 'POST', headers: { 'content-type': 'application/json', cookie }, body: JSON.stringify(song) });
  assert.equal(added.status, 201);
  const before = await state(TV);
  const code = (await tell('return')).match(/\d{4}/)[0]; // already running, so nothing changes

  const reader = (await fetch(`${PHONE}/events`)).body.getReader();
  await reader.read();
  await tell('leave');
  await (async () => { while (!(await reader.read()).done); })().catch(() => {}); // the connection was closed
  await assert.rejects(fetch(`${PHONE}/`), 'phones are refused at once, rather than left waiting');
  await tell('leave'); // twice is harmless
  assert.equal((await tell('return')).match(/\d{4}/)[0], code, 'the TV code still works');
  assert.deepEqual(await state(TV), before);
  await tell('restart');
  assert.deepEqual(await state(TV), before, 'also after switching the TV off');
});
