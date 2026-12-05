# Diary for Android

Diary is a standalone Android app for private notes. The APK contains the app; use does not require Chrome, a browser account, a server, or an internet connection.

## Privacy

- The app requests no internet permission. Notes are encrypted before being written to the app's private SQLite database.
- AES-GCM encrypts note contents. A passphrase-derived key uses PBKDF2-SHA-256 and is kept in memory only while unlocked.
- Android's system document picker reads files you choose. Imported originals are encrypted with the note.
- JSON, TXT, Markdown, CSV, HTML, XML, YAML, and log files are readable and searchable. Google Keep JSON imports use the note title, text, and checklist items; export metadata is omitted. HTML imports show readable body text only: tags, scripts, styles, hidden sections, and common export metadata are discarded. No note text is summarized or rewritten. Original HTML/JSON stays encrypted as a recovery attachment. Other formats are stored as encrypted attachments; they are not text-indexed.
- On first unlock after this upgrade, previously imported HTML and Google Keep JSON notes are converted in place to the same clean view. No re-import is needed if you restore your encrypted backup.
- Make an encrypted backup regularly. Android can erase app storage when the app is uninstalled or device data is cleared. The passphrase cannot be reset.

## Build and install

Every change to `native/` builds a debug APK through GitHub Actions. Download the `diary-android-apk` artifact from the latest successful **Build Diary Android app** run, extract `app-debug.apk`, and install it on the phone. Android may ask you to allow installs from the app used to open the APK. Once installed, launch **Diary** from the app list. The app itself works fully offline.

Before replacing an older CI-built APK, export an encrypted backup from it. These debug builds use different signing keys, so Android cannot install the new APK over the old one. Uninstall the older app only after the backup is saved, install the new APK, then choose **Restore an encrypted backup** on the first screen. The restored notes are cleaned on first unlock.

The standalone APK is the private notebook. A polished public/online “Digital Palace” can be developed separately later; this repository currently does not publish the notebook app as a website.
