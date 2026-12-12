# Local to Cloud

Automatic backup of phone folders to your own Google Drive, for Android.

Pick folders on your phone (Camera, Documents, WhatsApp media, …) and Local to Cloud keeps
copying new and changed files into a **Local to Cloud** folder in your Google Drive.

## What version 0.1 does

- Backs up any folder you pick, including subfolders
- Runs automatically every 15 min, 1 hour, 6 hours or 24 hours
- **Wi-Fi only** by default, so it never uses your mobile data pack
- Optional "only while charging"
- Activity log of every upload and problem
- English and Bangla
- **Never deletes anything**, on the phone or in Drive

## Privacy

Files go straight from the phone to the user's Google Drive over HTTPS. There is no server in between.
The app uses only the `drive.file` permission, so it can see only the files it created itself,
not the rest of the user's Drive.

## Building

Every push to `main` builds on GitHub Actions:

- a signed `.apk` to install on a phone for testing
- a signed `.aab` to upload to Google Play Console

Both are attached to a pre-release on the [Releases page](../../releases).

Signing uses these repository secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
Without them, the build falls back to a debug key.

## Google sign-in setup

Google sign-in works only after an **Android OAuth client** exists in Google Cloud Console for:

- Package name: `com.jnaeemx.localtocloud`
- SHA-1 of the signing key (and later the Play App Signing key)

and the **Google Drive API** is enabled in the same project.

Developer: Sk Md Jannatul Naeem
