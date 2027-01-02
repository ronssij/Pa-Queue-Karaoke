# Karaoke that runs on the TV

Date: 2027-01-02
Status: done. Released in 1.2.0, with version 1.5 of the TV app.

Items marked **(proposal)** were not asked for; they are suggested defaults.

## Goal

Open Pa Queue ka? on the TV and sing. No laptop or phone has to run anything.
Guests still scan the QR code, and the host still uses Admin on a phone.

The laptop app keeps working, and the same TV app can still connect to a laptop.

## Not included

- Running karaoke on a phone. Most of this work could be reused for an Android phone later.
- Karaoke in the background while the TV shows something else.
- Updates by themselves. A new version is installed the same way as the first.

## Approaches

| Option | For | Against |
|---|---|---|
| **Rewrite the server in Java (pick)** | The app stays small and starts fast. The TV app is already Java. Same web pages. | Rules exist twice, in `server.js` and in Java, so a later change to them is made twice. |
| Put Node inside the TV app and run `server.js` as it is | One server for everything. | The Node build for phones (nodejs-mobile) is based on old Node 18 and had no code changes after October 2024 in the listing found. `server.js` needs a newer Node. Much larger app. |
| Run the rules as JavaScript in a hidden web page | Shares `queue.js`. | Android closes web pages when a TV is short of memory. That would stop karaoke, not just the picture. |

**Keeping the two servers the same:** the server tests talk to karaoke over the network, like a phone
does. The Java server is written without anything Android-only, so it also runs on the Mac, and the same
tests check both. `tv-app/test.sh` runs them, and also plays 200 random evenings through both versions of the queue rules.

## How it works for people

**First start.** The TV asks once: **Run karaoke on this TV**, or **Connect to a laptop or another TV**.
It remembers the answer. Holding Back for two seconds on the empty QR screen asks again. It does nothing during a song.
A TV that already used a laptop is not asked, and keeps using it.

**Setting the passcode.** The passcode is chosen on a phone, because typing on a remote is slow.
Until there is one, the TV shows the Admin address, a 4-digit setup code and a QR code that fills both in. The phone
chooses the passcode. During a song, the code appears on the TV as soon as a phone opens Admin. So only someone who can see the TV can claim it, and the code is gone after that.

**Forgot the passcode?** In the TV's settings, clear the app's data. This also clears the queue and disconnects other TVs.

**A second TV** installs the same app, chooses Connect, and enters the TV code from Admin, as now.

**Leaving the app** pauses the song. Phones show "Reconnecting" until karaoke is opened again. The queue is saved.

**Turning the TV off** stops karaoke. The queue is still there the next time.

## Parts

- `Queue.java`: song order and link reading, the same rules as `queue.js`.
- `Json.java`: a strict JSON reader and writer, so the code tested on the computer is exactly what runs on the TV.
- `KaraokeServer.java`: a small web server with the same addresses and answers as `server.js`.
- `MainActivity.java`: the first question, starting the server, announcing it on the Wi-Fi.
- QR code: Nayuki's QR Code generator, a small MIT-licensed Java library, copied into the project with its license.
- Pages: the same files from `public/`, packed into the app. Text that says "on the computer" changes to suit both.
- `/tv.apk` serves the app's own file, so one TV can install karaoke on the next.

The TV page opens at `localhost`, as it does through the tunnel now, because YouTube refuses some songs at a
bare number address.

## Safety

The same rules as the laptop: only the TV itself, a paired TV or the admin can skip, unknown website addresses are refused,
requests are size-limited, and five wrong codes or passcodes lock. The setup code locks after five wrong tries
until the app is reopened. The passcode is stored only as a salted PBKDF2 hash, because Android has no
built-in scrypt.

One new limit: the TV also limits how many connections it holds open, so one device cannot use up its memory.

## Step 2 results

Measured on a TCL Smart TV Pro (Android 11, 4 cores, 2 GB memory), 2027-01-02, with a test copy of the app.

- A full song played at 1920x1080 without a stall, and the next one started by itself. About 1% of frames were dropped.
- It stayed smooth during 20 page loads at once and several passcode checks. 220 to 265 MB of memory stayed free.
- One phone and a laptop reserved songs. A second real phone has not been tried.
- The queue was back about 5 seconds after the app was restarted.
- Checking a passcode took 7 seconds at 100,000 PBKDF2 rounds, so it now uses 10,000, which takes about half a second.

**Ads:** YouTube listed none for the 8 videos tried in its embedded player on the Mac, or the one checked on the TV.
An experimental ad blocker, `tv-app/experimental/adblock.js`, is only in apps built with `ADBLOCK=1`. It is against
YouTube's terms, may stop working at any time, and never goes into a release.

## Step 4 results

Tried on the same TV on 2027-01-02.

- Leaving the app lets phones go within a second. Opening it again takes about 2 seconds, and the song goes on from the same place.
- After standby, karaoke came back by itself with the queue kept. Updating the app keeps the queue and the passcode too.
- While open, the TV announces itself on the Wi-Fi like a laptop does, so another TV can find it.
- Not tried: a real second TV. There was none, so connecting one is only covered by the shared server tests.

## Step 5 results

A shorter test than planned, accepted by the host as good enough. Tried on 2027-01-02, from a first start.

- The passcode was chosen from a phone, and one song played from one phone for about 4.5 minutes. The app did not crash, and about 250 MB of memory stayed free at the lowest.
- The host reported no problems.
- Not tried: three songs in a row, a second phone, and the laptop closed. The laptop was on the whole time, though it ran no karaoke.

## Steps

1. **Server in Java.** Done when the shared server tests pass against it on the Mac.
2. **Try it on the TV.** The server inside the TV app with one real song. Done when a song plays smoothly while two
   phones reserve songs. If it stutters, stop and decide again.
3. **First start and passcode.** The question, the setup code, and asking again. Done when a cleared TV can be set up with only a
   phone and the remote.
4. **Leaving, returning and a second TV.** Done when the queue survives reopening the app and turning the TV off,
   and connecting to the laptop still works.
5. **Real evening test.** Three songs from two phones with the laptop closed.
6. **Publish.** New release on GitHub, after asking.

## Risks

- The TV's address can change after a restart. The QR code always shows the current one, but a saved bookmark may stop working.
- Some TVs close apps aggressively when another app opens. Karaoke then starts again from the saved queue.

## Decisions needed

None open.
