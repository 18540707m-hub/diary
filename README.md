# Diary for Android

Diary is a standalone Android app for private notes. The APK contains the app; use does not require Chrome, a browser account, a server, or an internet connection.

## Privacy

- The app requests no internet permission. Notes are encrypted before being written to the app's private SQLite database, using an AES-GCM key held by Android Keystore on this phone.
- Diary has no app password. The Android phone lock is the access boundary: anyone with access to the unlocked phone can open the notebook. Android Keystore protects stored note contents; reinstalling or clearing app data removes the local key, so keep an encrypted backup.
- Encrypted backups have their own password, separate from app access. Restoring a previous v1 encrypted backup asks for its old passphrase once, then converts notes to the phone's Keystore key.
- Voice recordings are optional. Diary requests microphone permission only when recording is started; saved recordings are encrypted in the same local notebook. Audio playback uses a temporary file in app-private cache.
- **Select all & export text for analysis** creates one unencrypted NDJSON file containing the text of all searchable notes, but no original attachments. No per-note selection or sending is needed. Use it only for offline analysis on this phone; save it to device storage rather than a cloud provider, and delete the export when finished. Diary warns before creating it.
- Android's system document picker reads files you choose. Imported originals are encrypted with the note.
- JSON, TXT, Markdown, CSV, HTML, XML, YAML, and log files are readable and searchable. Google Keep JSON imports use the note title, text, and checklist items; export metadata is omitted. HTML imports show readable body text only: tags, scripts, styles, hidden sections, and common export metadata are discarded. No note text is summarized or rewritten. Original HTML/JSON stays encrypted as a recovery attachment. Other formats are stored as encrypted attachments; they are not text-indexed.
- On first unlock after this upgrade, previously imported HTML and Google Keep JSON notes are converted in place to the same clean view. No re-import is needed if you restore your encrypted backup.
- ChatGPT and other online processing are not included. Diary has no network permission, so notes cannot be sent to an external model from this app.
- Make an encrypted backup regularly. Android can erase app storage when the app is uninstalled or device data is cleared.

## Build and install

Every change to `native/` builds an APK through GitHub Actions. Without persistent signing secrets, the workflow makes a temporary debug APK; it cannot update an installed build in place. For reliable future updates, create a signing keystore once and add the base64-encoded keystore as the `DIARY_KEYSTORE_BASE64` GitHub Actions secret, plus `DIARY_KEYSTORE_PASSWORD`, `DIARY_KEY_ALIAS`, and `DIARY_KEY_PASSWORD`. Keep a secure offline copy of the keystore and passwords. Once configured, the workflow signs every release with the same key and Android can update Diary in place without deleting its notes.

The first install using a new signing key still cannot replace an older differently signed APK. Export an encrypted backup from the older app, uninstall it, install the newly signed APK, and restore the backup once. After that, releases using the same persistent signing key update in place and preserve app data.

Before replacing an older CI-built APK, export an encrypted backup from it. These debug builds use different signing keys, so Android cannot install the new APK over the old one. Uninstall the older app only after the backup is saved, install the new APK, then choose **Restore backup** and enter the old backup passphrase once. The notes are re-encrypted for this phone and the old app passphrase is no longer used.

## Local stylometry of Diary notes

To analyze the notes stored inside Diary without sending them to GitHub Actions, ChatGPT, or any other service, choose **Select all & export text for analysis** and save `diary-text-export.ndjson` in **Downloads on this device**. This export is plaintext, so keep it local and delete it when analysis is complete. In Termux, run the repository's `diary_stylometry.py` against the export. It uses Python's standard library only, creates note-level and aggregate metrics without copying note contents, titles, or filenames into the reports, and makes no network requests.

The standalone APK is the private notebook. A polished public/online “Digital Palace” can be developed separately later; this repository currently does not publish the notebook app as a website.


## Temporary private browser viewer

This repository also includes `private-viewer/`, a local-only viewer for a Takeout ZIP or the Diary NDJSON text export. It supports full-note reading, search, sorting, the Politics, Dreams, Math, Meditation, and Food keyword groups, and manual group labels. Start it from Termux using the instructions in [`private-viewer/README.md`](private-viewer/README.md). It binds to `127.0.0.1`, keeps note text in memory, and saves only group labels in Termux's private home folder. The viewer code is in this public repository; **never add note exports or label files to GitHub and do not enable GitHub Pages for the viewer**. This provides a local browser workspace, not an Internet-hosted private server.
