# Pa Queue ka?

Videoke for your home Wi-Fi. An Android TV or a laptop runs it, and guests reserve YouTube songs from their phones.
Guests need no app and no account.

<img src="desktop/icon.png" width="128" alt="Pa Queue ka app icon">

## Download

| For | File |
|---|---|
| Mac, Intel or Apple chip | [Pa-Queue-ka-mac.dmg](https://github.com/ronssij/Pa-Queue-Karaoke/releases/latest/download/Pa-Queue-ka-mac.dmg) |
| Windows, 64-bit (not tested on a real Windows laptop yet) | [Pa-Queue-ka-win.exe](https://github.com/ronssij/Pa-Queue-Karaoke/releases/latest/download/Pa-Queue-ka-win.exe) |
| Android TV or Google TV | [Pa-Queue-ka-tv.apk](https://github.com/ronssij/Pa-Queue-Karaoke/releases/latest/download/Pa-Queue-ka-tv.apk) |

The apps are not signed, so the computer warns the first time:

- **Mac:** open it once, then System Settings, Privacy & Security, Open Anyway.
- **Windows:** More info, Run anyway. When the firewall asks, allow private networks, or phones can't connect.

## Start singing

1. Open the app on the laptop. In Admin, choose a passcode.
2. Put the TV app on the TV (below), open it and type the TV code from Admin. No TV? Use the menu Karaoke, Karaoke screen on the laptop.
3. Guests join the same Wi-Fi and scan the QR code on the screen.
4. To reserve, guests copy a link in YouTube and paste it on the page. Next songs lists the queue and Share shows the QR code.

In Admin, drag a song to move it, swipe it left to remove it, or press Skip to end the one playing.

Closing the windows leaves karaoke running. Use the PQ icon in the Mac menu bar or the Windows tray to see the
current song and the next 10, open the windows again or quit.

Keys on the laptop's karaoke screen: Enter pauses or resumes, Down then Enter skips, Esc goes back to the full song and then leaves full
screen. Ctrl+1 and Ctrl+2 (Cmd on a Mac) show the karaoke screen and Admin.

## Karaoke without a laptop

The TV app can run karaoke by itself. On the first start, choose **On this TV** and scan the code on the TV to choose your admin
passcode on your phone. To be asked again where karaoke runs, hold Back for two seconds while no song is playing.
Forgot the passcode? Clear the app's data in the TV's settings. This also clears the queue.

## TV app

On the TV, open `http://<laptop-ip>:3000/tv.apk` in a downloader app, typing the `http://` too. In Admin, **TV code** shows the exact address.
Or copy the APK to a USB drive and open it with a file manager. Allow that app to install unknown apps when the TV asks.

The TV app finds the laptop by itself and asks once for the TV code. On the remote, OK pauses or resumes, and starts at once during the
countdown. Down then OK skips. Back hides the singer and the list; pressed again, it leaves the app.

## Good to know

- Everything stays on your network. The internet is used only for YouTube and the lettering font.
- Guest Wi-Fi that keeps devices apart stops phones from reaching the laptop.
- YouTube may show ads, and some videos can't be played outside YouTube. Those are skipped.

## Run from source

Needs Node 22 or later.

    npm install
    npm start               # server only, then open http://localhost:3000/admin and /tv
    npm run app             # the laptop app
    npm test
    tv-app/test.sh          # the same tests on the Java server that runs on the TV, needs a JDK
    tv-app/build.sh         # writes tv-app/build/karaoke.apk, needs the Android SDK and a JDK
                            # ADBLOCK=1 adds an experimental ad blocker: against YouTube's terms, never in a release
    npm run installers      # writes the .dmg and .exe to desktop/dist; build the TV app first, it is included

`npm start` keeps its queue and passcode in `data/`. Forgot the passcode? Delete `data/passcode.json` and restart. Delete
`data/queue.json` to start fresh, which also disconnects TVs.

The design and its reasons are in [docs/plans](docs/plans/2026-12-31-local-karaoke-design.md).

### With Lerd on a Mac

Lerd starts karaoke when you log in and restarts it if it stops. From this folder: `lerd pause` turns it off, `lerd unpause` turns it on
and `lerd restart` restarts it. The laptop app opens this one if it is already running.
