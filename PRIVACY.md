# Privacy Policy — Marmalade STT

_Last updated: 2026-12-20_

Marmalade STT is a **speech-to-text app that works entirely on your
device**. What you say is turned into text on your phone. Your voice and
your words are never sent anywhere, and there is no analytics, tracking,
or account of any kind.

## Summary

- **Your audio never leaves your phone.** Speech is recognized on the
  device. Audio is processed in memory and is never saved to storage or
  uploaded.
- **No cloud speech service.** Recognition never uses a cloud or online
  speech service, including Google's. There are no API keys to enter and
  no accounts to sign in to.
- **We collect nothing.** No analytics, tracking, telemetry, crash
  reporting, ads, or accounts. There is no Marmalade server, so we could
  not collect your data even if we wanted to.
- **The internet is used only to download speech models.** Nothing about
  you or what you say is sent.

## What stays on your device

- **Your voice.** Audio from the microphone is held in memory only while
  it is being recognized, then discarded. It is never written to storage,
  never sent over the network, and never kept as a recording.
- **The text you dictate.** It goes to the app or keyboard you are
  dictating into, and nowhere else.
- **Audio files you transcribe.** When you pick an audio file on the
  Dictate screen or share one to the app, the app reads it where it is,
  decodes it in memory a moment at a time and turns it into text on your
  phone. It makes no copy of the file and sends it nowhere.
- **Text from an audio file, until you see it.** If a file finishes
  while the Dictate screen isn't in front (the app is in the background,
  closed, on another tab, or behind a dialog), or you leave the Dictate
  screen within a moment of it showing the text, the text and the file's
  name are kept in the app's private storage, so they are still there if
  Android closes the app. The text is kept as it was recognized, before
  your cleanup and replacement settings, which are applied when it's
  shown. The same goes for the text so far of a file that stopped early
  or that you cancelled from the notification, with why it stopped. They
  are deleted once the Dictate screen has shown the text to you for a
  moment, or sooner if you clear it or close its card, when you start
  another file, and if the app can't read them back. Otherwise they stay, even if you never
  open the app again. The audio itself is never saved.
- **Text you save as a file.** Save as file writes the text in the
  Dictate box as a .txt file where you choose in Android's file picker,
  and nowhere else. If a cloud storage app syncs that folder, that app
  may upload it. While the file picker is open, the text in the box and
  the audio file's name are kept in the app's private storage, so they
  are not lost if Android closes the app behind the picker. They are
  deleted as soon as the picker returns, whether the file was saved or
  you cancelled. If the picker never returns (for example, you swipe the
  app away while it's open), they are deleted once the Dictate screen has
  shown the text to you again for a moment, or sooner if you clear it,
  and if the app can't read them back. Otherwise they stay, even if you
  never open the app again.
- **Your settings.** They are stored in app-private storage on your phone.
- **Your keyboards.** The setup guide looks at which keyboards are installed
  and turned on, to tell you how each one's mic key gets to Marmalade. It
  reads this on the phone, keeps nothing and sends it nowhere.
- **Your languages.** To suggest speech models for the languages you speak,
  the app reads your phone's languages, the language you set for this app,
  and the languages of the keyboards you have turned on. It reads them on
  the phone and sends them nowhere. Your changes to "Languages you speak"
  (the languages you tick or untick) and Settings →
  Recognition language are stored, with your settings. So is the list of
  your languages that a speech model is for, so the voice keyboard can tell
  the models which languages to listen for without reading your phone's
  languages each time; it is updated whenever they change.

The app turns Android backup off, so none of this is copied to a cloud
backup or moved to a new phone during device transfer.

## Network activity

When you download a speech model, the app fetches the model files over
HTTPS from fixed, pinned addresses listed in the app. Each file is
checked against a pinned SHA-256 hash before it is used. These are ordinary file downloads: no information
about you or your speech is sent beyond what any HTTPS download needs.
The app introduces itself only as "MarmaladeSTT", not with your phone's
model or Android version.
Once a model is installed, recognition works fully offline.

The models are published as release files on GitHub, so GitHub serves
these downloads and handles each request (for example, its server logs)
under its own privacy policy.

Apart from model downloads, the app contacts no server. Marmalade has no
server of its own, and recognition never uses a cloud or online speech
service, Google's included.

Links in the app open in your browser, such as the ones under Settings →
Support (Support development, More Marmalade, Report a bug) and the source
and license links on the open-source licenses screen. Report a bug opens a
new GitHub issue with the app version, the build (F-Droid or Play), the
Android version and the phone model already filled in, so these are part of
the page address your browser loads. You decide whether to submit the issue.

## Importing and exporting models

A model can also be installed from files instead of downloaded, and an
installed model's files can be copied out, for example to move a model to
another phone. You pick the files or the folder
in Android's own file picker: the app reads only the files you pick (or
those directly in the folder you pick) and writes only into a new folder
inside the one you pick, and it holds no storage permission. Every imported file is checked against the same pinned
SHA-256 hashes as a download before it is used; anything else is refused.
An export copies the model files and a list of their SHA-256 hashes. Copy
download links puts the model's download addresses on your clipboard.
While an import or export runs, the app keeps its access to the folder you
picked, and a note of which folder that is in its private storage; both
go when it ends. The app itself sends none of this anywhere. If you export into a folder
that a cloud storage app syncs, that app may upload what is put there.

## Permissions and why they are needed

- **`INTERNET`**: only to download speech models, as described above.
- **Microphone (`RECORD_AUDIO`)**: to hear you while you dictate. The
  microphone is used only while dictation is active, and Android asks for
  your permission before the first use. On the voice keyboard you can choose
  to listen through a connected Bluetooth headset's microphone instead (its
  Bluetooth key, off unless you turn it on). That needs no other permission,
  the app never reads the headset's name, and the audio is handled exactly
  as the phone's microphone audio is.
- **Foreground service (`FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_DATA_SYNC`, `FOREGROUND_SERVICE_MEDIA_PROCESSING`)**:
  keeps a model download, or the transcription of an audio file, going when
  the screen turns off or you switch apps. It runs only while one does.
- **`WAKE_LOCK`**: keeps the phone's processor awake while an audio file is
  transcribed with the screen off, and only until it is done.
- **Notifications (`POST_NOTIFICATIONS`, Android 13+)**: to show an audio
  file's progress and say when it is done. Android asks once, when you
  transcribe your first file; if you say no, the file is still transcribed,
  with its progress on the Dictate screen.

## Deleting your data

There is nothing on our side to delete, because nothing is sent to us.
Everything the app stores (your settings, downloaded models, and the
text of an audio file you haven't seen yet) lives in app-private storage
on your phone. Uninstalling the app, or clearing its
storage in Android's app settings, removes all of it.

## Children's privacy

Marmalade STT collects no data from anyone, including children, and
contains no ads and no in-app purchases.

## Changes to this policy

If this policy changes, the updated version will be published in the app
repository with a new "Last updated" date.

## Contact

Questions about privacy can be sent to:

> **maxwellw@posteo.com**
