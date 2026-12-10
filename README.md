# Git Folder & File Push

**Code name: `GitHub Folder and File Upload `**

An ARM64 Android app that pushes whole folders and individual files from your phone to GitHub with the **real Git**, keeping the complete folder structure. It also ships a real terminal with **Git, Python 3, pip, requests, Nano and Bash** built in: no Termux and no manual setup.

- App id: `io.gitpush` · Min Android 8.0 (API 26) · Target SDK 28 · **ARM64 (arm64-v8a) only**
- Built either from **one Google Colab notebook** or by **GitHub Actions** (this repository)

---

## 1. Project structure

```
GitFolderPush/
├── .github/
│   └── workflows/
│       └── build-apk.yml          # GitHub Actions: build + verify + upload the signed APK
├── scripts/
│   ├── build_runtime.py           # downloads Termux aarch64 packages, builds the runtime ZIP
│   └── verify_apk.py              # checks ABI, permissions, signature, runtime contents
├── app/
│   ├── build.gradle.kts           # applicationId io.gitpush, minSdk 26, targetSdk 28, arm64-v8a only
│   └── src/main/
│       ├── AndroidManifest.xml    # INTERNET + storage permissions
│       ├── assets/
│       │   └── gfp_runtime.zip    # generated at build time (Git, Python, pip, requests, Nano, Bash)
│       ├── res/                   # theme, adaptive launcher icon
│       └── java/io/gitpush/
│           ├── MainActivity.kt    # screen stack, dialogs, shared push state
│           ├── ScreensCore.kt     # boot/self-check, login, dashboard
│           ├── ScreensPush.kt     # repo selector, source list, numbered preview, push run screen
│           ├── Storage.kt         # storage permission + in-app internal-storage browser
│           ├── TerminalScreen.kt  # terminal UI (Termux terminal-view) + extra keys row
│           ├── Runtime.kt         # runtime install/extract, process runner, credential socket server
│           ├── GitHub.kt          # GitHub REST client (validate token, list repos, conflict checks)
│           ├── PushEngine.kt      # conflict inspection + the real Git push job
│           ├── Saf.kt             # recursive folder scan, selection parser (A, 1,3,4, 2-5)
│           ├── Crypto.kt          # AES-256-GCM token vault in the Android Keystore
│           └── Ui.kt              # dark developer theme and view helpers
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
└── README.md
```

---

## 2. How it works (Direct Folder & File Push)

1. **Sign in** with a GitHub Personal Access Token. The app validates it against the GitHub API and checks that it can write to at least one repository (classic token: `repo` scope; fine-grained token: *Contents: Read and write*).
2. **Pick the destination repository** from the list of every repository your token can see. Read-only repositories are marked and cannot be selected.
3. **Browse internal storage** with the app's own file browser. Hidden folders such as `.github` are shown. Tick any mix of folders and files.
4. For every ticked folder choose:
   - **Whole folder**: the folder itself is uploaded, e.g. `Downloads/...`
   - **Only the contents**: the folders and files inside it are uploaded directly, without the outer folder name.
5. **Preview**: the app scans recursively and shows a numbered, hierarchical list:

   ```
   A = ALL
   1 = Project/
   2 = Project/main.py
   3 = Project/assets/
   4 = Project/assets/logo.png
   5 = README.md
   ```

   `A` selects everything, `1,3,4` selects those items, `2-5` selects a range. Selecting a folder number selects everything inside it. `A` is never treated as a file name or Git command.
6. **Commit message and branch** (defaults to the repository's default branch; a new branch name is created from the default branch).
7. **Existing-file check** (GitHub API): for every path that already exists the app shows
   `FILE ALREADY EXISTS: <filename>` with **SKIP**, **REPLACE** or **CANCEL**. Nothing is overwritten silently. A path where a folder and a file clash is reported as a path conflict.
8. **The push** runs real Git commands from the bundled runtime: shallow `git clone` (or `git init` for an empty repository) → files copied to their **original relative paths** → `git add` → `git commit` → `git push`. Progress and Git output are shown live, and **Cancel** stops the running Git process.
9. **Verification**: after the push the app asks GitHub whether the branch now points at the new commit and reports exactly what happened: files pushed, replaced, skipped, too large, failed.

### Rules the engine follows

| Topic | Behaviour |
|---|---|
| Folder structure | Never flattened. Every selected file is uploaded inside its original folders. |
| Empty folders | Git cannot store empty folders, so an empty `.gitkeep` file is added inside them. It is shown in the preview. |
| Nested `.git` folders | Skipped (they would turn into broken sub-repositories). `.github` is included normally. |
| Symbolic links | Skipped. |
| Large files | Over 50 MB: warning. Over 100 MB (GitHub's hard limit): skipped and reported. |
| Errors | Authentication, permission, network, rate-limit, rejected-push and repository-rule errors are shown in plain words. |
| Token handling | The token is never written to disk in plain text, never logged, never placed in the Git command line. |

---

## 3. Terminal

The **TERMINAL** screen is a real PTY shell (bash) with:

- `git` (clone, status, add, commit, push, pull, fetch, branch, checkout, log, remote, config, ...). Pushing to github.com works without typing credentials: a small helper (`git-credential-gfp`) asks the app for the token over a private local socket that only this app can use.
- `python3`, `pip` (pure-Python packages), and **`requests`** with certificate verification. `python hello.py` is created for you.
- `nano` for creating and editing files, then `python file.py` to run them.
- An extra-keys row (ESC, TAB, CTRL, ALT, arrows, symbols). Pinch to change the font size.

Run `gfp-selftest` to prove it works on your phone: it prints the Git/Python/Nano/requests versions, sends real GET, POST, PUT, PATCH and DELETE requests over HTTPS, and checks that a bad certificate is rejected.

---

## 4. Build

### Option A: Google Colab
Open `Git_Folder_and_File_Push_Builder.ipynb` in Colab and choose **Runtime → Run all**. It configures the SDK, writes the source, builds the runtime, builds the APK, verifies it and gives you the download.

### Option B: GitHub Actions (this repository)
1. Upload this whole repository to GitHub (branch `main`).
2. The **Build ARM64 APK** workflow starts on push (or run it from the *Actions* tab).
3. Download **GitFolderFilePush-arm64-apk** from the run's *Artifacts*.

Optional: add the repository secret `KEYSTORE_BASE64` (base64 of your `.jks`, alias `gfp`, password `gfppass123`) so every build is signed with the same key. Without it a new key is generated each time, so **uninstall the old app before installing a new build**.

### What the build does
1. Installs JDK 17, Android SDK 34 and Gradle 8.9.
2. `scripts/build_runtime.py` resolves and downloads the **aarch64** Termux packages (git, python, python-pip, nano, bash, dash, coreutils, grep, sed, findutils, diffutils, less, ncurses-utils, tar, gzip, openssl, ca-certificates, curl and their dependencies), checks every binary is AArch64 and every needed library is present, installs `requests` and its dependencies, and packs everything into `gfp_runtime.zip`.
3. The hard-coded prefix `/data/data/com.termux` inside the binaries is rewritten to `/data/data/io.gitpush`. Both have exactly the same length, which is why the app id is `io.gitpush`.
4. Gradle builds and signs the release APK (ARM64 only).
5. `scripts/verify_apk.py` checks: ARM64-only native code, package id, permissions, target SDK, signature, bundled runtime.

On first launch the app extracts the runtime into its private storage and runs a self-check (Git, Python + TLS, requests, pip, Nano, Bash). Failures are shown on screen, never hidden.

---

## 5. Permissions

| Permission | Why |
|---|---|
| `INTERNET` | GitHub API, `git push`, Python `requests`. Granted at install. |
| `MANAGE_EXTERNAL_STORAGE` (All files access), `READ/WRITE_EXTERNAL_STORAGE` | Requested only when you open **Direct Folder & File Push**, so the in-app browser can read the folders and files you choose (including hidden ones). |

No camera, microphone, location, contacts or other hardware permissions.

### Token security
The token is encrypted with **AES-256-GCM**. The key is created inside the **Android Keystore** and cannot be exported. Only the encrypted blob is stored. You can **Replace token** or **Logout** (this deletes the blob and the key) from the dashboard.

---

## 6. "Play Protect: unsafe app / app blocked" and VirusTotal

### Why Play Protect warns about this APK
You install the APK yourself (sideloading), and it is not from the Play Store. Android and Play Protect are cautious about such apps. The usual reasons for the warning here:

- The APK is signed with a **self-generated key** from your own build, from an unknown developer.
- The app asks for **All files access** (`MANAGE_EXTERNAL_STORAGE`), which Play Protect treats as sensitive.
- It targets **an older Android SDK (28)** on purpose. This is what allows the bundled Git and Python binaries to run from app storage on every Android version. Newer phones can therefore show *"This app was built for an older version of Android"*.
- It contains native executables (Git, Python, Nano) that a scanner may look at closely.

This is a warning about *unrecognised* software. It is not a detection of malware.

### What to do
1. When the dialog appears, tap **More details → Install anyway** (wording varies by phone). If you see **Send app for scanning**, you can choose it; Google then checks the app.
2. If the install is blocked outright, open **Play Store → profile → Play Protect → Settings** and temporarily turn off *Scan apps with Play Protect*, install, then turn it back on. Only do this for a build you made yourself.
3. If an older build with a different signing key is installed, **uninstall it first** (a signature mismatch also blocks the install).

### How to check the file yourself 
1.**[VirusTotal Repot Open](https://www.virustotal.com/gui/file/8537b57b327ad833b500661fc5643168db2a37cfc80fedc9ec9ab297efa2ce34?nocache=1)**
**File** and upload the APK (or paste the file's SHA-256 in the search box).
2. Read the **Detection** tab. Zero detections means none of the scanning engines flagged the file.
3. Typical tags for this app: `android`, `apk`, `contains-elf`. The `contains-elf` tag is expected, because the APK carries native ARM64 libraries.
4. Compare the **SHA-256** shown on VirusTotal with the hash printed by the build (`SHA-256:` in the Colab output / the workflow log) to confirm you scanned the same file.

**Example report (build scanned on 2026-12-10)**

| Field | Value |
|---|---|
| File | `Git Folder File push.apk` |
| Result | **0 / 68 engines flagged it** ("No security vendors flagged this file as malicious") |
| SHA-256 | `8537b57b327ad833b500661fc5643168db2a37cfc80fedc9ec9ab297efa2ce34` |
| Size | 31.20 MB |
| Tags | `android`, `contains-elf`, `apk` |

Every build has its own hash and file size, so your own APK will show different values.

A clean VirusTotal report means no known malware signature matched. It does not by itself prove the app is bug-free; run `gfp-selftest` in the terminal to verify the bundled tools on your phone.

---

## 7. Limitations

- ARM64 phones only.
- `pip` installs pure-Python packages only (there is no compiler on the device).
- Keep the app open during a push (no background service, to avoid extra permissions).
- Android work profiles / secondary users are not supported because the runtime lives in the primary user's data folder.
- Files larger than 100 MB cannot be pushed to GitHub without Git LFS.

## 8. Troubleshooting

| Problem | Fix |
|---|---|
| Runtime check failed at startup | Tap **RETRY SETUP**. If it fails again, the error text on screen shows which tool broke. |
| `.github` not visible | Use **+ BROWSE INTERNAL STORAGE** inside the app, grant All files access. Hidden items appear there. |
| `AUTHENTICATION ERROR` | Use **Replace token** on the dashboard and create a token with the `repo` scope. |
| `REJECTED BY GITHUB RULES` | A branch rule or secret-scanning push protection blocked the push. Remove the secret or change the rule. |
| `REMOTE CHANGED` | Someone pushed to the branch during your upload. Run the push again. |
| Update refuses to install | Uninstall the old build first (different signing key). |




# TOKEN PERMISSIONS NOTICE

• Normal files and folders to a normal repository:
  repo permission is enough.
  (Classic token: "repo" scope. Fine-grained token: Contents = Read and write.)

• If you also upload GitHub workflow files (.github/workflows/...):
  workflow permission + repo permission are both required.
  (Classic token: "repo" + "workflow" scopes. Fine-grained token: Contents = Read and write
  + Workflows = Read and write.)
  Without it, GitHub rejects the push.

• Organization repositories may additionally need an allow-list / approval:
  authorize the token for SAML SSO, or get it approved by the organization owner
  if the organization restricts personal access tokens.
