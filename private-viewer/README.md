# Private Diary Viewer

This is a temporary, local-only browser for exported notes. It reads a Google Takeout `.zip` (HTML notes) or Diary `.ndjson` export on the phone, then lets you search, sort, filter, and assign groups. It automatically applies the user-defined Politics, Dreams, Math, Meditation, and Food keyword groups. Notes are never sent to an AI or an external server.

## Run on Android with Termux

The repository contains viewer code only. **Do not put note exports or label files in this public GitHub repository.** The server binds to `127.0.0.1`, not the Wi-Fi interface.

```sh
cd ~/diary
git pull
python private-viewer/server.py "$HOME/storage/downloads/takeout-20261117T151931Z-1-001.zip"
```

Open `http://127.0.0.1:8765/` in the browser on the same phone. Keep Termux running while viewing notes. Press **Ctrl+C** in Termux to stop the local server.

To view the Diary app's complete text export instead, use **Select all text notes & export** in Diary, save the unencrypted NDJSON file locally, then pass that path to `server.py`:

To transfer notes assigned to the **Dreams** group into Dream Atlas, tap **Export Dream group** beside **Export labels**. On Android Chrome, choose **Downloads** in the Save file dialog. Then in Dream Atlas choose **Import Diary dreams**, open the Android file picker’s menu, select **Downloads**, and choose the JSON file. If your browser falls back to its own download list, use Chrome’s ⋮ → Downloads → Share → Files, then save it under Downloads. The transfer stays on the phone and is not uploaded. The JSON is unencrypted; keep it private. Re-importing the same Diary note IDs is skipped.

```sh
python private-viewer/server.py "$HOME/storage/downloads/diary-text-export.ndjson"
```

Python's standard library is sufficient; no packages, accounts, APIs, or network access are needed by the viewer.

## Privacy and data handling

- The selected ZIP/export is read by Termux and parsed into server memory. The original file is never changed.
- The browser uses the local server only. Notes are not uploaded, synced, or persisted by the viewer.
- Group labels only are saved in a hidden JSON file under Termux's private home directory. The file is separated by a fingerprint of the selected export. **Do not copy it into the repository.**
- **Export labels** downloads a labels-only file; it contains no note text. Keep it private as it may reveal how you grouped note numbers.
- The viewer displays note text using plain text rendering; imported HTML is stripped to visible text and is never executed.
- This is a local viewer, not an Internet-hosted private site. Do not enable GitHub Pages for this folder.
- The app's text export is unencrypted. Keep it on the phone and delete it when you no longer need it. The encrypted Diary backup remains the recovery copy.
- Attachments and voice recordings are not included in these text exports.

## Current Politics rules

English keywords are case-insensitive. Russian keyword roots include common inflected forms. The standalone letter `Z` matches as a separate word only. A note can belong to every group whose rules it matches. Matched terms are shown in the viewer. You can add or remove groups by hand. Tap **Read full note** to expand the complete text in the list; the original note text is read-only here.
