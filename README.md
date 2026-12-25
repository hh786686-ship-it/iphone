# ColorNote Decoder for Android

A small offline Android app for reading and exporting ColorNote device backups.

## Build
GitHub Actions builds a debug APK whenever code is pushed to `main`, and also supports manual runs from the Actions tab. Download the `ColorNote-Decoder-APK` artifact from a successful run.

## Privacy
The app has no Internet permission. The selected backup is processed on-device. Do not upload your backup or recovered notes to this repository.

## Current format support
The decoder handles the documented ColorNote NOTE header, AES-128-CBC backup encryption (default password `0000`), uncompressed format 8 and zlib-compressed format 9, and note records in section 2. Older legacy backup layouts and encrypted note bodies may need additional compatibility work.
