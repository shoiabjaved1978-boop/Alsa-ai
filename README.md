# ELSA AI (com.elsa.ai)

Native Kotlin Android assistant powered by Google Gemini. Android 10+ (API 29). No third-party app libraries.

## Status: read this first
The APK has **not been compiled or run on a device**. Tested: calculator, safety rules, backend proxy.
Expect that the first build may show compile errors; paste them back to get them fixed.

## Easiest build: GitHub Actions
1. Create a private GitHub repository and upload the contents of this folder (including `.github`).
2. Actions tab → "Build ELSA AI APK" → Run workflow.
3. Download the `elsa-ai-debug` artifact and install the APK.

## Build in Termux
Shortcut: inside the project folder run `bash build-termux.sh`. Manual steps follow.
Use Termux from F-Droid or GitHub. Needs about 4 GB free.
On a computer, just open the folder in Android Studio instead.

```sh
pkg update && pkg install openjdk-17 aapt2 unzip wget
termux-setup-storage
cd ~ && unzip ~/storage/downloads/ElsaAI.zip

# Android SDK (get the current "command line tools only" link from developer.android.com/studio)
mkdir -p ~/android-sdk/cmdline-tools && cd ~/android-sdk/cmdline-tools
wget https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
unzip commandlinetools-linux-*.zip && mv cmdline-tools latest
export ANDROID_HOME=$HOME/android-sdk
yes | sh $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager --licenses
sh $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager "platforms;android-35" "build-tools;35.0.0"

# Google's aapt2 is built for PCs, so use Termux's
mkdir -p ~/.gradle
echo "android.aapt2FromMavenOverride=$PREFIX/bin/aapt2" >> ~/.gradle/gradle.properties

cd ~/ElsaAI
echo "sdk.dir=$ANDROID_HOME" > local.properties
sh gradlew assembleDebug
cp app/build/outputs/apk/debug/app-debug.apk ~/storage/downloads/elsa.apk
```
Open `elsa.apk` from Downloads to install.

If aapt2 fails to load `android-35`, Termux's copy is too old: use GitHub Actions, or an ARM64 aapt2 that supports API 35.

## First run
1. Settings → paste your Gemini API key (from aistudio.google.com) → Save and connect.
   If the default model is unavailable to your key, use "Choose from available models".
2. Allow microphone, camera, calendar and notifications as needed.
3. For files and code projects, choose a workspace folder.
4. For screen control: turn on the switch, Save, then enable ELSA in Accessibility settings.
   On Android 13+ a sideloaded app is blocked at first: App info → ⋮ → Allow restricted settings.
5. For a female voice, pick one under Voice and test it (Android does not label voices by gender).

## Secure backend (keeps the Gemini key out of the app)
Same phone, in a second Termux session:
```sh
pkg install nodejs
cd ~/ElsaAI/backend
cp .env.example .env && nano .env     # set both values
set -a; . ./.env; set +a
termux-wake-lock && node server.js
```
In ELSA: turn on "Use my secure backend", URL `http://127.0.0.1:8787`, token = `APP_TOKEN`.
For production, host `server.js` on a server behind HTTPS (set `HOST=0.0.0.0` behind your TLS proxy).
The shared token suits personal use only; public distribution needs per-user sign-in and quotas.

## Features and limits
| Feature | Notes |
|---|---|
| Chat, Hindi/Urdu/English, personality, memory | Memory is opt-in and each item is approved |
| Voice input, TTS, continuous mode | Depends on the phone's speech service and installed voices |
| Wake word "Elsa" | Only while ELSA is on screen; the recognizer may beep |
| Speak and listen at once | **Not implemented**; tap the mic to interrupt |
| Screen control, app launching | Accessibility service; some apps block it |
| YouTube | Official search links and media keys; no ad blocking |
| Vision | Photo or image sent to Gemini; no live camera feed |
| Documents | Text, PDF, images up to 10 MB; no DOCX |
| Web search | Google Search grounding; may be billed |
| Weather | Open-Meteo, free for non-commercial use |
| Reminders | May arrive a few minutes late |
| Calendar | Reads 7 days; new events need you to press Save |
| Code and projects | Writes files into the workspace; explains Termux commands but does not run them |

## Safety
Approval prompts are enforced in code. "Ask before every tap" is on by default. If you turn it off,
a keyword check catches common send/pay/delete buttons, but it can miss some.
Screen text is sent to Gemini while screen control is in use, so do not use it on banking or private screens.
Publishing on Google Play would need to meet its accessibility and AI policies.

## Structure
```
settings.gradle, build.gradle, gradle.properties, gradlew, gradle/
.github/workflows/build.yml
backend/server.js, .env.example
app/build.gradle
app/src/main/AndroidManifest.xml
app/src/main/res/{layout,values,drawable,xml}
app/src/main/java/com/elsa/ai/
  MainActivity.kt  SettingsActivity.kt  Elsa.kt
  ai/        GeminiClient, Agent (tool loop), Persona
  control/   ElsaAccessibilityService, SafetyPolicy
  tools/     ToolRunner, Calculator, Weather, Workspace
  voice/     VoiceController (speech in and out)
  data/      Prefs (Keystore encryption), Stores
  reminders/ Reminders and receivers
  ui/        AvatarView, Confirm, Insets
```
