# Diary for Android

Diary is a standalone Android app for private notes. The APK contains the app; use does not require Chrome, a browser account, a server, or an internet connection.

## Privacy

- The app requests no internet permission. Notes are encrypted before being written to the app's private SQLite database, using an AES-GCM key held by Android Keystore on this phone.
- Diary has no app password. The Android phone lock is the access boundary: anyone with access to the unlocked phone can open the notebook. Android Keystore protects stored note contents; reinstalling or clearing app data removes the local key, so keep an encrypted backup.
- Encrypted backups have their own password, separate from app access. Restoring a previous v1 encrypted backup asks for its old passphrase once, then converts notes to the phone's Keystore key.
- Voice recordings are optional. Diary requests microphone permission only when recording is started; saved recordings are encrypted in the same local notebook. Audio playback uses a temporary file in app-private cache.
- Android's system document picker reads files you choose. Imported originals are encrypted with the note.
- JSON, TXT, Markdown, CSV, HTML, XML, YAML, and log files are readable and searchable. Google Keep JSON imports use the note title, text, and checklist items; export metadata is omitted. HTML imports show readable body text only: tags, scripts, styles, hidden sections, and common export metadata are discarded. No note text is summarized or rewritten. Original HTML/JSON stays encrypted as a recovery attachment. Other formats are stored as encrypted attachments; they are not text-indexed.
- On first unlock after this upgrade, previously imported HTML and Google Keep JSON notes are converted in place to the same clean view. No re-import is needed if you restore your encrypted backup.
- ChatGPT and other online processing are not included. Diary has no network permission, so notes cannot be sent to an external model from this app.
- Make an encrypted backup regularly. Android can erase app storage when the app is uninstalled or device data is cleared.

## Build and install

Every change to `native/` builds a debug APK through GitHub Actions. Download the `diary-android-apk` artifact from the latest successful **Build Diary Android app** run, extract `app-debug.apk`, and install it on the phone. Android may ask you to allow installs from the app used to open the APK. Once installed, launch **Diary** from the app list. The app itself works fully offline.

Before replacing an older CI-built APK, export an encrypted backup from it. These debug builds use different signing keys, so Android cannot install the new APK over the old one. Uninstall the older app only after the backup is saved, install the new APK, then choose **Restore backup** and enter the old backup passphrase once. The notes are re-encrypted for this phone and the old app passphrase is no longer used.

The standalone APK is the private notebook. A polished public/online “Digital Palace” can be developed separately later; this repository currently does not publish the notebook app as a website.
