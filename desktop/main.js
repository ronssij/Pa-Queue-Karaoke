// The laptop app: runs the karaoke server and shows its admin page. The karaoke screen, for playing
// songs on this computer instead of a TV, opens from the menu. Closing the windows leaves karaoke
// running behind an icon in the menu bar (Mac) or tray (Windows), until Quit.
import { app, BrowserWindow, dialog, Menu, powerSaveBlocker, shell, Tray } from 'electron';
import { join } from 'node:path';
import { songLines } from './songs.js';

const PORT = process.env.PORT || 3000;
const HOME = `http://localhost:${PORT}`;
const TITLE = 'Pa Queue ka?';
const MAC = process.platform === 'darwin';
let karaoke, admin;
let tray; // kept here, or the icon disappears when memory is cleaned up

process.env.DATA_DIR ||= join(app.getPath('userData'), 'karaoke');

function open(path, options) {
  const win = new BrowserWindow({ backgroundColor: '#1226d4', ...options });
  const page = win.webContents;
  // Only our own pages open here. Anything else, such as a YouTube link, goes to the normal browser.
  page.setWindowOpenHandler(({ url }) => {
    if (url.startsWith('https://')) shell.openExternal(url);
    return { action: 'deny' };
  });
  page.on('will-navigate', (event) => { if (new URL(event.url).origin !== HOME) event.preventDefault(); });
  // On a Mac the Dock icon is there only while a window is.
  app.dock?.show();
  win.on('closed', () => { if (!BrowserWindow.getAllWindows().length) app.dock?.hide(); });
  win.loadURL(HOME + path);
  return win;
}

function bringBack(win) {
  if (win.isMinimized()) win.restore();
  win.show();
}

function openKaraoke() {
  if (karaoke) return bringBack(karaoke);
  karaoke = open('/tv', {
    width: 1280, height: 720, minWidth: 640, minHeight: 360, title: TITLE,
    // Songs start without a click and go on while the window is covered.
    webPreferences: { autoplayPolicy: 'no-user-gesture-required', backgroundThrottling: false },
  });
  const page = karaoke.webContents;
  page.setUserAgent(`${page.getUserAgent()} LocalKaraokeTV`); // tv.html looks for this
  // Esc works like Back on the TV remote, then leaves full screen.
  page.on('before-input-event', async (event, input) => {
    if (input.type !== 'keyDown' || input.key !== 'Escape' || input.isAutoRepeat) return;
    event.preventDefault();
    if (!await page.executeJavaScript('hidePanel()').catch(() => false)) karaoke?.setFullScreen(false);
  });
  const awake = powerSaveBlocker.start('prevent-display-sleep');
  karaoke.on('closed', () => { karaoke = null; powerSaveBlocker.stop(awake); });
}

function openAdmin() {
  if (admin) return bringBack(admin);
  admin = open('/admin', { width: 460, height: 760, minWidth: 360, title: `${TITLE} admin` });
  admin.on('closed', () => { admin = null; });
}

function trayIcon() {
  tray = new Tray(join(import.meta.dirname, MAC ? 'trayTemplate.png' : 'tray.png'));
  tray.setToolTip(`${TITLE} is running`);
  if (!MAC) tray.on('click', openAdmin); // on a Mac a click opens the menu
  trayMenu({ current: null, queue: [] });
  followQueue();
}

function trayMenu(state) {
  const { now, next } = songLines(state);
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: now, click: openAdmin },
    { type: 'separator' },
    ...next.map((label) => ({ label, click: openAdmin })),
    { type: 'separator' },
    { label: 'Admin', click: openAdmin },
    { label: 'Karaoke screen', click: openKaraoke },
    { type: 'separator' },
    { label: 'Quit karaoke', click: () => app.quit() },
  ]));
}

// The same live updates the pages use, so this also works when karaoke runs through Lerd.
async function followQueue() {
  try {
    const { body } = await fetch(`${HOME}/events`);
    let text = '';
    for await (const chunk of body.pipeThrough(new TextDecoderStream())) {
      const events = (text + chunk).split('\n\n');
      text = events.pop();
      const latest = events.findLast((event) => event.startsWith('data: '));
      if (latest) trayMenu(JSON.parse(latest.slice(6)));
    }
  } catch { /* karaoke stopped or restarted */ }
  setTimeout(followQueue, 2000);
}

function menu() {
  Menu.setApplicationMenu(Menu.buildFromTemplate([
    ...(MAC ? [{ role: 'appMenu' }] : []),
    {
      label: 'Karaoke',
      submenu: [
        { label: 'Karaoke screen', accelerator: 'CmdOrCtrl+1', click: openKaraoke },
        { label: 'Admin', accelerator: 'CmdOrCtrl+2', click: openAdmin },
        { type: 'separator' },
        { role: 'togglefullscreen', label: 'Full screen' },
        { type: 'separator' },
        { role: 'close' },
        ...(MAC ? [] : [{ role: 'quit' }]),
      ],
    },
    { role: 'editMenu' },
  ]));
}

// Karaoke may already run here without this app, for example through Lerd.
const alreadyRunning = () => fetch(`${HOME}/`).then((r) => r.text()).then((page) => page.includes(TITLE), () => false);

if (!app.requestSingleInstanceLock()) app.quit();
else {
  app.on('second-instance', openAdmin);
  app.on('activate', (event, hasWindows) => { if (!hasWindows && app.isReady()) openAdmin(); });
  app.on('window-all-closed', () => {}); // karaoke goes on for the TV and phones
  // Top-level await would hold back Electron's ready event.
  app.whenReady().then(async () => {
    try {
      const { start } = await import('../server.js');
      await start();
    } catch (e) {
      if (e.code !== 'EADDRINUSE' || !await alreadyRunning()) {
        dialog.showErrorBox('Karaoke could not start', e.code === 'EADDRINUSE'
          ? `Another program is using port ${PORT}. Close it, then open karaoke again.` : String(e.stack ?? e));
        return app.exit(1);
      }
    }
    powerSaveBlocker.start('prevent-app-suspension'); // the TV and phones need this computer awake
    menu();
    trayIcon();
    openAdmin();
  });
}
