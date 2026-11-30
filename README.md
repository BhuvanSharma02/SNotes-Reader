# SNote Reader

SNote Reader uploads shared Samsung Notes exports to a visible **SNote Reader** folder in Google Drive. Existing installations continue using their original Drive folder. The app renders the original SDOCX files on Android and keeps opened notes available offline. Sync progress appears above the library and existing notes stay available while uploads run.

## Build the APK

From the workspace root, run the following in a regular terminal with internet access, Android SDK Platform 37, JDK 17 or later, and Gradle 9.5.

```bash
./build.sh
```

The build uses Google Play services for Drive authorization. It reuses the renderer in the earlier cloud APK when available and otherwise fetches the pinned WebAssembly package from npm. You can also set `SDOCX_WASM_DIR` to the absolute path of a directory containing `sdocx.js` and `sdocx_bg.wasm`.

The signed output is `build/NotesReaderCloud.apk`. Keep `build/debug.keystore` so future releases can replace the installed APK and continue using the same Google OAuth registration.

## Set up Google Drive once as the app owner

1. In [Google Cloud Console](https://console.cloud.google.com/), create or select a project and enable the **Google Drive API**.
2. In **Google Auth Platform**, configure **Branding** and **Audience**. For a private test, use **External** with publishing status **Testing**, then add the Google accounts you want to use as test users. Under **Data Access**, add `https://www.googleapis.com/auth/drive.file`.
3. Under **Clients**, create an **Android** OAuth client. Enter package name `local.snotes.companion` and the SHA-1 of the signing key used by the APK. For the existing workspace key, the fingerprint is `98:5E:EB:31:25:D5:68:11:06:DD:80:61:7B:53:B3:11:A5:64:AF:72`. To verify it, run `keytool -list -v -keystore build/debug.keystore -storepass android -alias androiddebugkey`.
4. Install the new APK on both devices. Open **Account → Connect Google Drive** and select the same Google account on each. Each device needs Android 7.0 or later and Google Play services. App users choose their Google account inside SNote Reader and enter no project URL or API key.

Only the app owner configures Google Cloud and registers the APK signing key. Every device uses the same registered APK. In Testing, add each distinct Google account to the test-user list once. Users then just select that account and approve Drive access on the devices they use. For a broader rollout, follow [Google's OAuth publishing and verification guidance](https://developers.google.com/identity/protocols/oauth2/production-readiness).

## Copy your Supabase library

On a device that is already configured for your Supabase library, connect Google Drive and choose **Account → Copy notes from Supabase**. Copies go to Drive, existing Drive filenames take precedence, and the original files stay in Supabase. **Open Supabase library** lets you switch back. A failed transfer stays queued and **Sync** retries it.

## Settings and supported files

Open **Settings** in the library to choose System, Light, or Dark appearance and a grid or row layout. Google Drive and Supabase account controls are on the same screen. You can share a PDF alongside SDOCX notes in the same batch. PDF pages open with Android’s local PDF renderer and support page navigation and pinch zoom. Password-protected PDFs need an unlocked copy.

## Share and read

- Select one or more notes in Samsung Notes, choose **Share → Samsung Notes file**, then pick **SNote Reader**. Choose **Unfiled**, an existing folder, or **New folder**. The whole shared batch goes to the selected folder. Keep the app open while it shows upload progress.
- With Google Drive, folders appear as subfolders under **SNote Reader** and sync to other devices signed into the same account. In the app, tap a folder chip to filter the grid or search by title. Sharing the same exported filename into two different folders keeps two separate copies.
- Tap **Sync** on the other device. The tablet can be offline after its upload completes.
- The Android reader supports notes up to 128 MiB. Google Drive stores each note as one file. Re-sharing a filename into the same folder replaces that cloud copy. Opening a note downloads it for offline reading.
- **Vertical** reading keeps a bounded cache of vector pages so scroll-back uses the same ink and zoom quality as the first render.

The app bundles the GPL-3.0 renderer from [twangodev/sdocx](https://github.com/twangodev/sdocx). The supplied upstream source archive is the renderer source for this build.
