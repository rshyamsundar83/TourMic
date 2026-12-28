# TripMic test plan (v2.2.0)

Use two phones for the group tests. Wired headphones help for the first tests (no echo). Mark each line PASS / FAIL and note the phone.
First run **Settings > Self-test > Run self-test** and keep the report: it shows permissions, microphone modes, outputs, voices, player and translation state.

## 0. Install and update
| # | Step | Expected |
|---|------|----------|
| 0.1 | Uninstall old TripMic (all users / dual apps), install `TripMic-full.apk` (else `legacy`, then `lite`) | Installs, icon appears |
| 0.2 | Open the app | Setup wizard appears (first run) |
| 0.3 | Install a newer build over it | Installs without uninstalling, settings kept |

## 1. Setup wizard
1.1 Language chips switch English / Tamil text. 1.2 "Allow microphone and notifications" shows the Android prompt; the step shows a green tick. 1.3 Notification access opens Android settings; after enabling, tick appears (Realme: Settings > Apps > TripMic > Allow restricted settings first if the switch is greyed). 1.4 Offline voices line lists 6 languages with a tick or cross. 1.5 Open AIMP button opens AIMP (or the store). 1.6 Mic test: speak, bar moves, Stop works. 1.7 Finish goes to the Mic tab; Settings > Run setup again returns here.

## 2. Mic tab
2.1 Modes Announce / Karaoke / Bus change the hint text. 2.2 Hold the big button: red, you hear yourself, release stops (Announce). 2.3 Tap mode (Karaoke/Bus): tap starts, tap stops. 2.4 Level bar moves with your voice. 2.5 Output name shows the connected device; Bluetooth note appears for Bluetooth. 2.6 App delay shows ms while live. 2.7 Loudness Off/Medium/High/Max audibly changes volume. 2.8 Noise reduction Off/Medium/Strong: background noise drops. 2.9 Mute my mic silences you without stopping. 2.10 Mic volume slider works. 2.11 "Silence everything" stops mic, speech and pauses music. 2.12 Error text appears in red if the mic cannot open.

## 3. Music ducking (play a song in YouTube Music / AIMP / VLC)
3.1 Settings > Music while you talk: Duck: song gets quieter while you talk, returns after the restore delay. 3.2 Pause: song pauses and resumes. 3.3 Leave: song untouched. 3.4 Repeat 3.1-3.3 in each player you use.

## 4. Announce tab
4.1 Type English, Speak: spoken, with chime if enabled. 4.2 Tamil text spoken in Tamil. 4.3 Mixed Tamil + English + Hindi sentence: each part in its own language. 4.4 Turn Wi-Fi and mobile data off: speak English and Tamil again (needs offline voices). 4.5 Stop button stops speech. 4.6 Repeat count 3, gap 5 s, "until I stop" (Settings > Announcements). 4.7 Quick phrases: tap speaks; add; edit; delete; up/down; per-phrase repeat. 4.8 **Announcement voice** card: presets, pitch, speed, bass, treble, hall, loudness each change the sound; Test this voice; pick a voice per language. 4.9 **Translate and speak**: type English, target Tamil, Translate then Speak (online first, offline after packs). 4.10 Timed reminders: once and repeating, cancel one. 4.11 Quiz: scores, buzzer, timer end sound. 4.12 Head count: add names, tick, Announce missing.

## 5. Karaoke tab
5.1 Open the tab: mode becomes Karaoke; mic button is tap on/off. 5.2 Play a song in AIMP / YouTube Music: title, artist show; Follow-this-player chips list the players. 5.3 Prev / Play-Pause / Next control the player. 5.4 **Singing**: tap the mic button, sing: level bar moves, you hear yourself, the song is NOT quieter. The line "Mic is on (source)" shows the microphone mode used. If it fails a red message explains why. 5.5 Reverb and effects (Echo, Robot, Child, Deep, Harmony) change your voice. 5.6 Record voice, stop, play back, share, delete.
**Lyrics**: 5.7 Auto-fetch finds lyrics (internet). 5.8 Fetch online button. 5.9 Paste/Edit saves lyrics. 5.10 Import a .lrc file. 5.11 Synced lyrics: current line follows the song, centred, large; other lines smaller. 5.12 Plain lyrics: tap "Next line starts now" 3-4 times; highlight follows; "Save as synced" makes them synced next time. 5.13 +-0.25 s buttons shift timing; Settings > Self-test > Measure delay > "Match lyrics to what I hear". 5.14 Font A- / A+. 5.15 Full screen lyrics opens and closes on tap. 5.16 Duet colours with `A:` / `B:` prefixes.
**Languages**: 5.17 View: Original / Tamil letters / Tamil meaning / Both for English, Hindi, Telugu, Malayalam, Kannada songs. 5.18 Translation fills in line by line within a few seconds (online) and is saved; "Translate again" re-runs. 5.19 Offline only switch (Settings) + language packs downloaded: works with data off. 5.20 Tap any line: word card with Tamil letters and meaning; speaker button speaks it. 5.21 Word helper box: type `food` -> பூட் / உணவு.
**Other**: 5.22 Singer queue: add, remove, Call next singer announces. 5.23 Favourites, recents, search saved lyrics. 5.24 Built-in player: add songs, play, key +-6, tempo, A-B loop, lyrics follow. 5.25 Score dialog and applause at song end after singing.

## 6. Group tab (two phones, host on a hotspot)
6.1 Host: Start hosting shows address, PIN and QR. 6.2 Guest: Scan QR connects (or camera app opens the tripmic link; or type address + PIN). 6.3 Wrong PIN is refused. 6.4 Guest sings: host's speaker plays the voice; guest level bar moves. 6.5 Host list shows name, connection quality, level. 6.6 Per singer: volume, mute, solo (star), remove. 6.7 Per-singer Settings: reverb, bass, treble; **mic sensitivity, loudness and noise reduction of the guest's phone from the host**; guest sees "The host is controlling your mic settings". 6.8 Auto-mix lowers quiet mics. 6.9 Lock the room refuses new guests. 6.10 Mute all / Unmute all. 6.11 Stage mode: "Call next singer" makes only that guest audible. 6.12 Lyrics and title appear on the guest phone and follow the song. 6.13 Guest request a song: appears in host's queue. 6.14 Reactions: clap makes applause on the host. 6.15 Guest "Hear myself in my headphones" (use headphones). 6.16 Switch the guest's Wi-Fi off and on: it reconnects by itself. 6.17 Three or more guests at once. 6.18 Stop hosting disconnects everyone.

## 7. Output devices (Settings)
7.1 Output list shows connected devices. 7.2 Choose where voice and announcements go; start the mic: sound follows. 7.3 Hear myself on (second output) works with wired headphones. 7.4 With a wired mic plugged in and a Bluetooth speaker connected: voice and announcements stay on Bluetooth. 7.5 Open Android output switcher button.

## 8. Feedback and noise
8.1 Room check: stay quiet 25 s; message shows filters and safe gain. 8.2 Speak loudly near the speaker: no sustained howl (the "Feedback guard active" banner may show). 8.3 AI noise remover / echo canceller switches (Settings > Voice). 8.4 Fan / traffic noise is reduced between words.

## 9. Delay
9.1 Self-test > Measure delay near the speaker: wired / phone speaker under about 80 ms, Bluetooth about 150-300 ms. 9.2 With a wired connection singing feels live.

## 10. Widget, tile, notification, keys
10.1 Home widget: tap on/off, red "ON AIR". 10.2 Quick Settings tile toggles. 10.3 Auto-stop after silence (Settings timer). 10.4 Notification Stop mic / Silence all. 10.5 Headset button as talk key (Settings > Extras).

## 11. Settings
11.1 Language Tamil/English everywhere. 11.2 Simple / Advanced hides/shows options. 11.3 Talk button Hold / Tap. 11.4 Quiet hours lowers volume in the chosen hours. 11.5 Maximum loudness. 11.6 Battery saver below 20%. 11.7 Backup save and restore. 11.8 Language packs download (Wi-Fi). 11.9 Keep screen on.

## 12. Robustness
12.1 Deny microphone permission: clear message, no crash. 12.2 Incoming call during singing: mic stops, app survives. 12.3 Turn Bluetooth off while live: chime and red message. 12.4 Rotate the phone. 12.5 30 minutes continuous use: no heavy heat, battery drain is reasonable. 12.6 Swipe the app away while live: notification keeps it running; Stop mic works.

## Automated tests (run by GitHub on every push, job "unit-tests")
Lyrics timing, LRC parsing, language detection, title cleaning, mu-law audio packing, translation answer checks, lyric matching, English-to-Tamil-letters.
