# TripMic

Mic, announcements and karaoke for group travel. Your voice goes out through whatever audio is connected
(Bluetooth speaker, wireless or wired headphones) while a music player such as **AIMP**, YouTube Music or VLC keeps playing.
Interface in **English and Tamil**.

## What is in phase 1

**Mic tab** - Announce / Karaoke / Bus-mic modes, hold-to-talk or tap on/off, level meter, mute, panic "silence everything".
Songs duck (get quieter) or pause while you talk, then return after a delay you choose.

**Announce tab** - type and speak, quick phrases (add, edit, delete, reorder, per-phrase repeat), repeat count of any size or
"until stopped" with a gap, timed reminders (once or every N minutes), head-count helper ("announce who is missing").
Speech is offline when the phone has the voice data installed; Tamil and English are picked automatically per part of the text.

**Karaoke tab** - AIMP (or any player) is read through Android media sessions: title, position, play/pause/next/previous.
Lyrics follow the song: `.lrc` or plain text, Tamil or English, paste / import / fetch online (LRCLIB) / tap-to-sync,
automatic lyric lookup when a song starts (YouTube-style titles are cleaned first; results are saved for offline use), a player picker (Auto / AIMP / YouTube / YouTube Music / VLC ...),
duet colours (`A:` `B:` `AB:` prefixes), countdown, font size, +-0.5 s offset, favourites, recent songs, search saved lyrics,
singer queue ("call next singer"), voice effects (echo, robot, child, deep, harmony), reverb, voice recording with share,
and a just-for-fun score with applause when a song ends.

**Settings** - simple / advanced mode, talk-button behaviour, auto-stop after silence (timer + level), mic source
(phone / wired headset / Bluetooth headset), duck / pause / leave, latency (Lowest / Balanced / Safe), feedback protection
(Auto / Light / Strong, noise gate, low-cut, system noise suppression and echo cancel), loudness limiter, quiet hours,
battery saver, backup and restore.

**Setup wizard** on first run (language, permissions, lyrics access, offline voices, AIMP, mic test).
**Widget** and **Quick Settings tile** (tap on/off, red while live) and a notification with *Stop mic* / *Silence all*.

## Loudness and delay (v1.0.1)

* Automatic voice leveler (Settings -> Voice -> loudness Off / Medium / High / Max) brings your voice up to song level; background noise is not boosted.
* Clear-voice EQ, soft limiter (no harsh clipping), mic volume up to 1000 %.
* Capture uses the Android *voice performance* source (made for live karaoke) at the phone's native sample rate; buffers shrink to the minimum
  and grow automatically only if the phone starts to crackle. The Mic tab shows the app's own delay in ms.
* Bluetooth itself adds about 150-300 ms. Only a wired connection (3.5 mm, USB-C) or a low-latency Bluetooth codec can remove it.

## v1.0.2: clearer voice, less feedback, louder announcements

* **Background-noise remover** (spectral, Off / Medium / Strong; about -8 / -15 dB of steady noise in lab tests) and an **adaptive gate**
  that follows the room's noise level, so engine, fan and crowd noise is cut between words.
* **Anti-howl**: a tiny frequency shift (default 3 Hz, speakers only), a faster feedback detector (10 ms steps, 100 Hz - 8 kHz, wider
  notches for low "boom") and the leveler automatically backs off for a while after any feedback is detected.
* **Announcements** are rendered to audio, levelled and boosted before playing (Normal / Loud / Max).
* **Wired mic + Bluetooth speaker**: our voice and announcements are sent to the Bluetooth speaker on purpose. Music from other apps follows
  Android's own routing, which puts it on the wired jack - pick the Bluetooth speaker in Android's media output switcher.

## How the feedback guard works

1. Detects the output: headphones -> Light, speaker -> Strong (Auto).
2. Every ~21 ms it analyses the mic spectrum. A narrow tone that keeps rising is a howl: a notch filter is placed on it
   (deepened if it returns, expires after 30 s).
3. Noise gate, low-cut filter and a soft limiter stop it getting loud.

Thresholds are heuristics - tune them on a real phone and speaker.

## Notes and limits

* Android cannot detect press-and-hold on a widget or tile, so those always use tap on/off.
* A Bluetooth headset mic forces call mode (thin sound, more delay) - the phone mic is the default for that reason.
* Bluetooth adds 150-300 ms delay that no app can remove; song and voice share the same path, so they stay in sync.
* Key / tempo changes for AIMP: use AIMP's own equalizer and effects (Android does not let one app change another's audio).
* Recording captures your voice only (not the other app's music).
* Reminders need the foreground notification to stay alive.

## Build

* **GitHub (easiest):** push this repo, open *Actions -> Build APK*, download the `TripMic-debug-apk` artifact.
* **Android Studio:** open the folder, let Gradle sync (JDK 17), press Run.

```
git remote add origin <your repo url>
git push -u origin main
```

## Next phases

2. Multi-phone singing over Wi-Fi hotspot (guest phones stream mic to the host, host mixes, per-singer volume, auto-mix,
   lyrics shown on every phone, song requests).
3. Built-in player (key / tempo / A-B loop), headset-button talk key, place-based announcements, quiz helper,
   better vocal removal, bundled offline Tamil voice, note-by-note scoring.

Tamil text was written by an AI - please have a Tamil speaker review it.
