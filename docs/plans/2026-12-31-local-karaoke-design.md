# Local Karaoke: design and build plan

Date: 2026-12-31
Status: approved. Steps 1 to 7 done.
App name: Pa Queue ka?

Items marked **(proposal)** were not asked for; they are suggested defaults.

## What we are building

A karaoke night served from the Mac over the local Wi-Fi. Guests open a page on
their phones and queue their own songs from YouTube links. The TV plays them,
through an Android TV app or through the Mac connected to the TV.

Everything runs on the home network: no hosting, no cloud, no app store. The
only internet use is YouTube, for the videos and their titles, and Google Fonts.

## Goals

- Anyone on the Wi-Fi can queue songs without an app or an account.
- Every guest manages their own songs.
- Songs play one after another without the host touching anything.

## Not included

- Song search (needs a YouTube API key)
- Downloading or storing videos
- Accounts, passwords, access from outside the Wi-Fi
- Scoring, pitch detection, microphone effects

## Framework

**Recommendation: no framework. Node 22's built-in HTTP server and plain
HTML/JS, with one dependency (`qrcode`).**

| Option | For | Against |
|---|---|---|
| **Plain Node (pick)** | One command to start, no build step, few files. Live updates need one held-open HTTP response per phone. | No ready-made structure if this grows into a large app. |
| Laravel + Livewire/Reverb | Suits an app with accounts, a database and an admin area. | PHP app, database and WebSocket server to run for one in-memory list. |
| Nuxt or Next.js | Comfortable for many screens and shared components. | Build step and a large dependency tree for two pages. |

Revisit if accounts, song history or multiple rooms are wanted. Laravel would
then be the better fit.

## Screens

**TV page**, opened by the TV app, or on the Mac at `http://localhost:3000/tv`

- Start button, pressed once, because browsers block sound until a click (not
  needed in the TV app)
- "Get the mic!" and a 5 second countdown before each song, no score after it
- The video fills the TV while someone sings
- Paused, or after Down on the remote: singer, song number, reserved songs and Skip
- Nothing reserved: no side panel. No songs at all: only the welcome screen with
  the QR code for guests

**Phone page**, at `http://<mac-ip>:3000`

- First visit: a screen that asks for the name, then remembers it on the phone
- One minimal screen: the song playing now, the link box and Reserve song. The name at the top changes it
- Next songs opens a full screen with the queue, and Cancel on the guest's own songs. Hidden when nothing waits
- Share opens a sheet with the QR code
- Pasting a link reserves it. On iPhones a Paste button does this too: the clipboard API needs https, but
  Safari still allows `execCommand('paste')` and asks the guest. The page can't see whether anything was copied,
  so Paste shows only after the guest left the page and came back, most likely from YouTube

The look is a rented videoke machine: blue lyric screen, red number display,
coloured buttons and a "Pa-Queue-Ka!" splash. The agreed prototype is
`docs/prototype/videoke.html`; its score screen was dropped. The lettering font
(Kanit) comes from Google Fonts, with a system font when there is no internet.

## TV app (APK)

A small Android TV app that shows the TV page full screen. The queue, pages and
rules stay on the Mac, so most changes never need a new APK.

- **Works on:** Android TV, Google TV and Fire TV. Samsung (Tizen), LG (webOS)
  and Roku TVs cannot install APKs; those need an Android TV stick or box, or
  the Mac connected by HDMI or AirPlay.
- **Finding the Mac:** the server announces itself on the network with macOS's
  built-in `dns-sd`, and the app looks for it. Typing the address is the
  fallback.
- **Pairing:** the server prints a 4-digit code. It is entered once with the TV
  remote and remembered. Without it, any phone could open the TV page and skip
  songs. Five wrong codes lock pairing until a new code
  is made on the admin page or the server restarts.
- **Remote:** OK pauses or resumes, and Skip can be reached with the arrows. Back
  returns to the full screen song, or leaves the app if it is already showing.
- **Screen:** kept awake while the app is open.
- **Installing:** sideloaded from the Mac over Wi-Fi with `adb`, after turning
  on developer options on the TV. Or without them: download `/tv.apk` from the
  server, or use a USB drive. No Play Store.
- **Build tools:** Google's Android SDK in `~/Library/Android/sdk`. The app is
  plain Java built by `tv-app/build.sh`, so Gradle and Kotlin are not needed.

**Alternative considered:** run the whole server inside the TV app, so the Mac
is not needed. It means writing the server in Kotlin and reinstalling the APK
for every change. Worth doing later only if keeping the Mac on is a nuisance.

## Laptop app (Mac and Windows)

An Electron app that runs `server.js` itself and opens `/admin`. The karaoke screen, `/tv`, opens from the menu
in its own window, so it can sit on a projector while Admin stays on the laptop. Chosen over a small program that opens the
browser, because browsers block sound until a click and a terminal window would have to stay open.

- **Background:** closing the windows leaves the server running behind a menu bar or tray icon, until Quit.
- **Data** is kept in the user's app data folder, not next to the program.
- **Finding it from the TV:** `dns-sd` on a Mac, the `bonjour-service` package on Windows.
- **Address for phones:** Wi-Fi first, never a virtual adapter such as WSL or a VPN.
- **Not signed** with an Apple or Windows certificate. `desktop/sign.cjs` signs the Mac app without an
  identity, so no personal certificate ends up in it.

## Behaviour

**Order: first come, first served.** Songs play in the order they were reserved, whoever reserved
them. Until 2027-01-02, singers took turns, but that made the song numbers look shuffled.

**Host order.** On the admin page, the host drags a song by its handle to move it, or swipes it left to remove it.
With a keyboard, the arrow keys move the song and Delete removes it. Skip ends the song playing now, after a question. New songs still go to the end.
The TV code and the address for installing on another TV open as a sheet. Titles too long for their line scroll past.

**Song numbers.** Songs are numbered in the order they were reserved. Numbers start
again at 1 when the server starts with no songs.

**Ownership.** The server gives each phone a random secret in a cookie that page
scripts cannot read. It is stored with the song and never sent to other phones. Removing a song
requires the matching secret, so two guests may share a name safely.

**Adding.** The server extracts the video ID from `youtube.com/watch`,
`youtu.be`, `/shorts/`, `/embed/`, `/live/` and `music.youtube.com` links and
rejects anything else. It gets the title from YouTube's public oEmbed endpoint,
which needs no key. If YouTube rejects the video, the guest sees an error. If
YouTube cannot be reached, the song is added without a title.

**Advancing.** The TV page reports the ID of the queue entry that ended. The
server ignores the report unless that entry is still playing, so a repeated
report cannot skip two songs. A video that cannot play embedded is skipped
after a short on-screen message.

**Restart.** State is saved to `data/queue.json` after every change, written to
a temporary file and then renamed so a crash cannot leave it half-written.

## Safety

- TV page and ended accept requests only from the Mac itself or a paired
  TV. Skip also works for the admin.
- Changes require a JSON body, and the Host header must be `localhost` or the
  Mac's LAN address. This stops other websites from controlling the queue.
- Names and titles are inserted as text, never as HTML.
- Limits (proposal): name 30 characters, request 2 KB, 20 waiting songs per
  phone.

## Files

```
local-karaoke/
  package.json
  server.js          HTTP routes, live updates, saving
  queue.js           link parsing and song order
  queue.test.js      queue tests, using node:test
  server.test.js     server tests
  public/
    index.html       phone page
    tv.html          TV page
    admin.html       queue order and TV code, behind the passcode
    passcode.html    choose or enter the admin passcode
    pair.html        code entry, shown to an unpaired TV
    style.css        shared look
    videoke.js       shared drawing: number display, lettering, bulbs
  data/queue.json    created at runtime, git-ignored
  desktop/           laptop app: main.js, icon, Mac signing
  tv-app/            Android TV app (Java, one screen with a web view)
  docs/plans/
```

## Endpoints

| Method | Path | Who | Purpose |
|---|---|---|---|
| GET | `/` | everyone | Phone page |
| GET | `/tv` | Mac, paired TV | TV page |
| POST | `/pair` | TV | Exchange the 4-digit code for a saved token |
| GET | `/admin` | everyone | Admin page, or the passcode page until signed in |
| POST | `/passcode` | Mac | Choose the passcode, only while there is none |
| POST | `/login` | everyone | Enter the passcode. Five wrong ones pause that device for a minute |
| GET | `/code` | admin | The current TV code |
| POST | `/code` | admin | Make a new TV code, unlock pairing |
| POST | `/move` | admin | Move a waiting song up or down |
| POST | `/remove` | admin | Remove any waiting song |
| POST | `/clear` | admin | Remove every waiting song; the current one plays on |
| GET | `/tv.apk` | everyone | The TV app, for installing on another TV |
| GET | `/qr.svg` | everyone | QR code for the guest address |
| GET | `/events` | everyone | Live state (server-sent events) |
| POST | `/songs` | everyone | Add a song |
| DELETE | `/songs/:id` | owner | Remove a song |
| POST | `/next` | Mac, paired TV, admin | Song finished, failed or skipped |

## Build steps

1. **Queue logic.** `queue.js` with tests for link formats, song order,
   ownership and repeated "ended" reports.
   Done when `node --test` passes.
2. **Server.** Routes, live updates, saving, pairing, Mac-or-paired-TV checks.
   Done when songs can be added and removed with `curl`, the queue survives a
   restart, and skip is refused from an unpaired device.
3. **Phone page.**
   Done when two browser sessions see each other's songs live and can remove
   only their own.
4. **TV page.**
   Done when songs play in turn, the next starts by itself, and a video that
   blocks embedding is skipped.
5. **Playback check on the TV.** Install the Android tools and put a bare web
   view app on the TV that plays one YouTube video.
   Done when it plays with sound. If it does not, stop and choose another way
   before building the rest of the app.
6. **TV app.** Finding the Mac, pairing, remote control, keeping awake.
   Done when the TV reconnects by itself after the app and server restart.
7. **Try it for real.** Scan the QR code with a phone on the Wi-Fi and run
   three songs from two people.

## Known limits

- YouTube refuses some songs (error 150) when the page address is a bare IP.
  XJYfBD5CJrk and -FdBRqahQbM failed at `http://192.168.1.20:3000` and play at
  `localhost`. The TV app therefore opens the page as localhost and passes it
  through to the Mac (`Tunnel.java`). A plain browser on another device that opens
  `/tv` by IP still has the problem.
- A video can still be refused by its owner. Neither oEmbed nor YouTube's
  `playableInEmbed` flag is reliable, so the TV page skips it after 5 seconds.
- YouTube may show ads.
- Guest Wi-Fi networks that isolate devices will stop phones reaching the Mac.
- The Mac must stay awake. The server keeps it awake until two hours after the
  last song change, because Lerd runs the server all day. Its address can change if it rejoins the Wi-Fi; the
  QR code uses the current address.

- Typing the Mac's address in the TV app has not been tried on the TV.

## Decisions needed

None open. Decided: TCL TV with Google TV, plain Node.
