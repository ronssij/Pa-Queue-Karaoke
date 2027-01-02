import { spawn } from 'node:child_process';
import { createServer } from 'node:http';
import { randomBytes, randomInt, scryptSync, timingSafeEqual } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { networkInterfaces } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import QRCode from 'qrcode';
import { addSong, advance, moveSong, newState, parseVideoId, removeSong, MAX_WAITING } from './queue.js';

const ROOT = import.meta.dirname;
const PORT = Number(process.env.PORT) || 3000;
const DATA_DIR = process.env.DATA_DIR || join(ROOT, 'data');
const FILE = join(DATA_DIR, 'queue.json');
const PASSCODE_FILE = join(DATA_DIR, 'passcode.json');
const MAX_BODY = 2048;
const MAX_NAME = 30;
const MAX_WRONG_CODES = 5;
const MIN_PASSCODE = 6;
const LOGIN_PAUSE = 60000;

class HttpError extends Error {
  constructor(status, message) { super(message); this.status = status; }
}

// --- network -------------------------------------------------------------

// Picks the address phones can reach. Virtual adapters (Docker, WSL, VPNs) look like networks but lead nowhere.
const VIRTUAL = /vethernet|virtual|vmware|vbox|docker|wsl|hyper-v|tailscale|zerotier|vpn|^(utun|bridge|vmnet|tun|tap)/i;
export function pickAddress(networks) {
  const usable = Object.entries(networks).flatMap(([name, list]) => list
    .filter((a) => a.family === 'IPv4' && !a.internal && !a.address.startsWith('169.254.'))
    .map((a) => ({ name, address: a.address })));
  const rank = ({ name }) => VIRTUAL.test(name) ? 3 : name === 'en0' ? 0 : /wi-?fi|wlan|wireless/i.test(name) ? 1 : 2;
  return usable.sort((a, b) => rank(a) - rank(b))[0]?.address ?? 'localhost';
}

const addresses = () => Object.values(networkInterfaces()).flat().filter((a) => a.family === 'IPv4');

// Looked up each time because the address can change.
export const lanAddress = () => pickAddress(networkInterfaces());
const guestUrl = () => `http://${lanAddress()}:${PORT}`;

// Refusing unknown Host headers stops a website from reaching this server through a visitor's browser.
// Lerd serves this at a .test address, which no real website can have.
const knownHost = (host) => /^[a-z0-9-]+\.test$/.test(host) || ['localhost', ...addresses().map((a) => a.address)].some((h) => host === `${h}:${PORT}`);
// Lerd's web server connects from this Mac on behalf of others, and names them in x-forwarded-for.
const isThisMac = (req) => [req.socket.remoteAddress, ...(req.headers['x-forwarded-for']?.split(',') ?? [])]
  .every((address) => ['127.0.0.1', '::1', '::ffff:127.0.0.1'].includes(address.trim()));

// --- state ---------------------------------------------------------------

function load() {
  let text;
  try { text = readFileSync(FILE, 'utf8'); } catch (e) {
    if (e.code === 'ENOENT') return newState();
    throw e;
  }
  try { return { ...newState(), ...JSON.parse(text) }; } catch {
    renameSync(FILE, `${FILE}.broken`);
    console.warn(`Saved queue was unreadable. Moved to ${FILE}.broken and started empty.`);
    return newState();
  }
}

function save() {
  mkdirSync(DATA_DIR, { recursive: true });
  writeFileSync(`${FILE}.tmp`, JSON.stringify(state), { mode: 0o600 });
  renameSync(`${FILE}.tmp`, FILE);
}

// { salt, hash, tokens }, or null until a passcode is chosen. Deleting the file resets it.
function loadPasscode() {
  try { return JSON.parse(readFileSync(PASSCODE_FILE, 'utf8')); } catch (e) {
    if (e.code === 'ENOENT') return null;
    throw e; // starting without the passcode would leave admin open to be claimed
  }
}

function savePasscode() {
  mkdirSync(DATA_DIR, { recursive: true });
  writeFileSync(`${PASSCODE_FILE}.tmp`, JSON.stringify(lock), { mode: 0o600 });
  renameSync(`${PASSCODE_FILE}.tmp`, PASSCODE_FILE);
}

let lock;
let state;
const viewers = new Map(); // open live-update response -> guest cookie

function send(res, owner) {
  const view = (song) => song && {
    id: song.id, no: song.no, videoId: song.videoId, title: song.title, name: song.name, mine: song.owner === owner,
  };
  const data = { current: view(state.current), queue: state.queue.map(view), url: guestUrl() };
  res.write(`data: ${JSON.stringify(data)}\n\n`);
}

function changed() {
  save();
  keepAwake();
  for (const [res, owner] of viewers) send(res, owner);
}

// --- requests ------------------------------------------------------------

const cookies = (req) => Object.fromEntries(
  (req.headers.cookie ?? '').split(';').map((c) => c.trim().split('=')).filter((c) => c.length === 2),
);
const setCookie = (res, name, value) => res.setHeader('set-cookie',
  `${name}=${value}; HttpOnly; SameSite=Strict; Path=/; Max-Age=31536000`);
const newToken = () => randomBytes(24).toString('hex');
const guestOf = (req) => /^[0-9a-f]{48}$/.test(cookies(req).guest ?? '') ? cookies(req).guest : undefined;
const controlsTv = (req) => isThisMac(req) || state.tvTokens.includes(cookies(req).tv);

const isAdmin = (req) => lock?.tokens.includes(cookies(req).admin) ?? false;

async function readJson(req) {
  if (!req.headers['content-type']?.startsWith('application/json')) throw new HttpError(415, 'Send JSON.');
  let body = '';
  for await (const chunk of req) {
    body += chunk;
    if (body.length > MAX_BODY) throw new HttpError(413, 'That is too long.');
  }
  try { return Object(JSON.parse(body)); } catch { throw new HttpError(400, 'Send JSON.'); }
}

function json(res, status, data) {
  res.writeHead(status, { 'content-type': 'application/json' });
  res.end(JSON.stringify(data));
}

function page(res, file, mode) {
  res.writeHead(200, { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-cache' });
  const html = readFileSync(join(ROOT, 'public', file), 'utf8');
  res.end(mode ? html.replace('<body>', `<body class="${mode}">`) : html);
}

async function lookUpTitle(videoId) {
  const link = encodeURIComponent(`https://www.youtube.com/watch?v=${videoId}`);
  let res;
  try {
    res = await fetch(`https://www.youtube.com/oembed?format=json&url=${link}`, { signal: AbortSignal.timeout(5000) });
    if (res.ok) return String((await res.json()).title);
  } catch { /* YouTube unreachable: queue the song without a title */ }
  if ([400, 401, 403, 404].includes(res?.status)) {
    throw new HttpError(422, 'YouTube won’t let this video play here. Try another version of the song.');
  }
  return 'YouTube video';
}

let code;
let wrongCodes = 0;

function newCode() {
  const old = code;
  while (code === old) code = String(randomInt(10000)).padStart(4, '0');
  wrongCodes = 0;
}

function onlyAdmin(req) {
  if (!isAdmin(req)) throw new HttpError(403, 'Enter the admin passcode first.');
}

const hashOf = (passcode, salt) => scryptSync(passcode, salt, 32);
const wrongLogins = new Map(); // address -> { count, until }, so one guest can't lock the host out

function signIn(res) {
  const token = newToken();
  lock.tokens.push(token);
  savePasscode();
  setCookie(res, 'admin', token);
  json(res, 200, {});
}

const routes = {
  'GET /': (req, res) => {
    if (!guestOf(req)) setCookie(res, 'guest', newToken());
    page(res, 'index.html');
  },

  'GET /tv': (req, res) => page(res, controlsTv(req) ? 'tv.html' : 'pair.html'),

  'GET /admin': (req, res) => {
    if (isAdmin(req)) return page(res, 'admin.html');
    page(res, 'passcode.html', lock ? 'enter' : isThisMac(req) ? 'choose' : 'wait');
  },

  // Only for choosing the first passcode, and only on the Mac, so a guest can't get there first.
  'POST /passcode': async (req, res) => {
    const { passcode } = await readJson(req);
    if (lock || !isThisMac(req)) throw new HttpError(403, 'The passcode can only be chosen once, on the computer running karaoke.');
    if (typeof passcode !== 'string' || passcode.length < MIN_PASSCODE) {
      throw new HttpError(400, `Use at least ${MIN_PASSCODE} characters.`);
    }
    const salt = randomBytes(16).toString('hex');
    lock = { salt, hash: hashOf(passcode, salt).toString('hex'), tokens: [] };
    signIn(res);
  },

  'POST /login': async (req, res) => {
    const { passcode } = await readJson(req);
    const from = req.socket.remoteAddress;
    let wrong = wrongLogins.get(from);
    if (!wrong || wrong.until < Date.now()) wrong = { count: 0 };
    if (wrong.count >= MAX_WRONG_CODES) throw new HttpError(429, 'Too many wrong passcodes. Wait a minute, then try again.');
    if (!lock || !timingSafeEqual(hashOf(String(passcode ?? ''), lock.salt), Buffer.from(lock.hash, 'hex'))) {
      wrongLogins.set(from, { count: wrong.count + 1, until: Date.now() + LOGIN_PAUSE });
      throw new HttpError(403, 'Wrong passcode.');
    }
    wrongLogins.delete(from);
    signIn(res);
  },

  'GET /code': (req, res) => { onlyAdmin(req); json(res, 200, { code }); },

  'POST /code': async (req, res) => {
    onlyAdmin(req);
    await readJson(req); // the JSON requirement keeps other websites from calling this
    newCode();
    console.log(`  TV code:  ${code}`); // the one printed at start is now out of date
    json(res, 200, { code });
  },

  // For installing on another TV. The app holds no secrets, and a new TV still needs the TV code.
  'GET /tv.apk': (req, res) => {
    const file = join(ROOT, 'tv-app', 'build', 'karaoke.apk');
    if (!existsSync(file)) throw new HttpError(404, 'The TV app is not built yet. Run tv-app/build.sh.');
    const apk = readFileSync(file);
    res.writeHead(200, {
      'content-type': 'application/vnd.android.package-archive', 'content-length': apk.length,
      'content-disposition': 'attachment; filename="karaoke.apk"', 'cache-control': 'no-cache',
    });
    res.end(apk);
  },

  'GET /videoke.js': (req, res) => {
    res.writeHead(200, { 'content-type': 'text/javascript; charset=utf-8', 'cache-control': 'no-cache' });
    res.end(readFileSync(join(ROOT, 'public', 'videoke.js')));
  },

  'GET /style.css': (req, res) => {
    res.writeHead(200, { 'content-type': 'text/css', 'cache-control': 'no-cache' });
    res.end(readFileSync(join(ROOT, 'public', 'style.css')));
  },

  'GET /qr.svg': async (req, res) => {
    const svg = await QRCode.toString(guestUrl(), { type: 'svg', margin: 2 });
    res.writeHead(200, { 'content-type': 'image/svg+xml', 'cache-control': 'no-store' });
    res.end(svg);
  },

  'GET /events': (req, res) => {
    // The last header stops Lerd's nginx from holding updates back.
    res.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-store', 'x-accel-buffering': 'no' });
    viewers.set(res, guestOf(req));
    res.on('close', () => viewers.delete(res));
    send(res, guestOf(req));
  },

  'POST /songs': async (req, res) => {
    const body = await readJson(req);
    const owner = guestOf(req);
    if (!owner) throw new HttpError(400, 'Reload this page, then add the song again.');
    const name = String(body.name ?? '').trim().slice(0, MAX_NAME);
    if (!name) throw new HttpError(400, 'Enter your name first.');
    const videoId = parseVideoId(body.link);
    if (!videoId) throw new HttpError(400, 'That isn’t a YouTube video link. In YouTube, tap Share, then Copy link.');
    const title = await lookUpTitle(videoId);
    const song = addSong(state, { videoId, title, name, owner });
    if (!song) throw new HttpError(409, `You have ${MAX_WAITING} songs waiting. Remove one to add another.`);
    changed();
    json(res, 201, { title, no: song.no });
  },

  // by: places to move, negative for sooner. Overshooting stops at the end of the queue.
  'POST /move': async (req, res) => {
    onlyAdmin(req);
    const { id, by } = await readJson(req);
    if (!Number.isInteger(by)) throw new HttpError(400, 'Say how far to move the song.');
    if (!moveSong(state, id, by)) throw new HttpError(404, 'That song is no longer waiting.');
    changed();
    json(res, 200, {});
  },

  // Drops the waiting songs. The one on stage plays on.
  'POST /remove': async (req, res) => {
    onlyAdmin(req);
    const { id } = await readJson(req);
    const song = state.queue.find((s) => s.id === id);
    if (!song) throw new HttpError(404, 'That song is no longer waiting.');
    removeSong(state, id, song.owner);
    changed();
    json(res, 200, {});
  },

  'POST /clear': async (req, res) => {
    onlyAdmin(req);
    await readJson(req);
    state.queue = [];
    changed();
    json(res, 200, {});
  },

  // Used when a song finishes, and for the Skip buttons on the TV and the admin page.
  'POST /next': async (req, res) => {
    if (!controlsTv(req) && !isAdmin(req)) throw new HttpError(403, 'Only the TV or the admin can do that.');
    const { id } = await readJson(req);
    if (advance(state, id)) changed();
    json(res, 200, {});
  },

  'POST /pair': async (req, res) => {
    const body = await readJson(req);
    if (wrongCodes >= MAX_WRONG_CODES) throw new HttpError(429, 'Too many wrong codes. Make a new one on the admin page.');
    if (body.code !== code) {
      wrongCodes++;
      throw new HttpError(403, 'Wrong code. Check the admin page for the current one.');
    }
    wrongCodes = 0;
    const token = newToken();
    state.tvTokens.push(token);
    save();
    setCookie(res, 'tv', token);
    json(res, 200, {});
  },
};

async function handle(req, res) {
  try {
    if (!knownHost(req.headers.host)) throw new HttpError(403, 'Unknown address.');
    const path = req.url.split('?')[0];
    if (req.method === 'DELETE' && path.startsWith('/songs/')) {
      const owner = guestOf(req);
      if (!owner || !removeSong(state, path.slice('/songs/'.length), owner)) {
        throw new HttpError(404, 'That song is no longer in your queue.');
      }
      changed();
      return json(res, 200, {});
    }
    const route = routes[`${req.method} ${path}`];
    if (!route) throw new HttpError(404, 'Not found.');
    await route(req, res);
  } catch (e) {
    if (!(e instanceof HttpError)) console.error(e);
    if (res.headersSent) return res.end();
    // Close so an oversized body is not read to the end.
    if (e.status === 413) res.setHeader('connection', 'close');
    json(res, e.status ?? 500, { error: e instanceof HttpError ? e.message : 'Something broke on the server.' });
  }
}

// Lerd runs this server all day, so the Mac may sleep again two hours after the last song change.
let awake;
function keepAwake() {
  awake?.kill();
  awake = spawn('caffeinate', ['-i', '-t', '7200'], { stdio: 'ignore' });
  awake.on('error', () => {}); // only macOS has it
}

// Lets the TV app find this computer. Without it, the address can be typed on the TV.
async function announce() {
  const failed = () => console.warn('  Could not announce this server. Type its address in the TV app.');
  const name = `Local Karaoke ${PORT}`;
  if (process.platform === 'darwin') { // macOS has its own tool
    const helper = spawn('dns-sd', ['-R', name, '_karaoke._tcp', 'local', PORT], { stdio: 'ignore' });
    helper.on('error', failed);
    process.on('exit', () => { helper.kill(); awake?.kill(); });
  } else {
    const { Bonjour } = await import('bonjour-service');
    new Bonjour({}, failed).publish({ name, type: 'karaoke', port: PORT }).on('error', failed);
  }
  for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => process.exit());
}

// Also called by the laptop app, in desktop/main.js.
export function start() {
  state = load();
  if (!state.current && !state.queue.length) state.reserved = 0; // a new night starts at number 1
  lock = loadPasscode();
  newCode();
  // Comments keep idle connections open and reveal phones that have left.
  setInterval(() => { for (const res of viewers.keys()) res.write(':\n\n'); }, 25000);
  return new Promise((ready, failed) => {
    createServer(handle).listen(PORT, () => { announce(); ready(); }).on('error', failed);
  });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  start().then(() => {
    console.log(`\n  Guests:   ${guestUrl()}\n  This computer: http://localhost:${PORT}/tv\n  Admin:    ${guestUrl()}/admin${lock ? '' : ` (first choose a passcode: http://localhost:${PORT}/admin)`}\n  TV code:  ${code}\n`);
  }).catch((e) => {
    console.error(e.code === 'EADDRINUSE' ? `Port ${PORT} is busy. Karaoke may already be running: open http://localhost:${PORT}/admin` : e);
    process.exit(1);
  });
}
