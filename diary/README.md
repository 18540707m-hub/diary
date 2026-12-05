# Diary

A private, offline-first notebook for a phone. The app stores note data in the browser's IndexedDB on the device and encrypts each note with AES-GCM. A passphrase-derived key uses PBKDF2-SHA-256. The key is held in memory only while the notebook is unlocked.

## Deploy

This repository's GitHub Pages workflow publishes the files in this directory. In the repository, open **Settings → Pages** and set **Build and deployment → Source** to **GitHub Actions**. After the workflow succeeds, open `https://18540707m-hub.github.io/diary/` in Chrome on the phone, unlock or create the notebook, then use Chrome's menu → **Add to Home screen**. Open it once while online so the offline shell can be cached. Then it works without a connection.

The repository and the published app code are public. The app makes no API calls and loads no third-party scripts, fonts, analytics, or remote services. The service worker caches only the app shell. Imported files and notes are never sent to GitHub Pages; GitHub receives the app source code only. Anyone may inspect or copy the app, but a visitor cannot see notes stored in your phone's browser profile.

## Import

Choose multiple files or use **Import a folder**. Import supports text and JSON files directly; JSON is formatted for reading and remains searchable. Other files, including PDF and Word documents, are preserved as encrypted attachments that can be downloaded again, but their content is not indexed or searchable. Each file is limited to 30 MB. Imports are encrypted one by one and can be stopped by closing the app, though already completed files remain saved.

An encrypted backup contains ciphertext and minimal record metadata. It can be restored on another device with the backup's passphrase. Keep an extra backup somewhere safe; browser storage can be cleared by the operating system or by clearing site data. The passphrase cannot be reset, and losing it means the notes cannot be decrypted.

## Local data and limits

- Notes stay in this browser profile on this device. There is no cloud sync or account.
- The app locks after ten minutes without interaction, or after the phone has been away from the app for two minutes.
- The passphrase encrypts notes at rest, but anyone who can unlock the phone and knows the passphrase can read them.
- Offline use begins after the first online visit and service-worker installation. A private/incognito tab may discard its stored notes when closed; use a normal browser profile.
- The app does not yet parse the contents of PDF, DOCX, or other binary notebook formats. Those files are stored privately as attachments.
