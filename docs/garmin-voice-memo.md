# Garmin voice memos (fork addition)

Memos recorded with the Voice Memo watch app
([pshaddad89/garmin-voice-memo](https://github.com/pshaddad89/garmin-voice-memo), private)
arrive here through Garmin Connect, are transcribed with the active provider, and stay as a
reminder until marked done. Open them in Dictate settings > **Voice memos**.

All new code is in `app/src/main/kotlin/dev/patrickgold/florisboard/dictate/garmin/`.

## Existing files touched

| File | Change |
|---|---|
| `app/build.gradle.kts` | Connect IQ Mobile SDK dependency; `proguard-garmin.pro` added to the R8 rules |
| `app/src/main/AndroidManifest.xml` | Two permissions (media playback service, exact alarms) and the new components in one marked block; Garmin's unused binding service removed |
| `app/.../app/settings/dictate/DictateScreen.kt` | One row, "Voice memos", below the Wear OS row |
| `app/.../dictate/overlay/DictateAccessibilityService.kt` | One line, so the unlock card can use the floating button's overlay |

New files outside the package: `app/proguard-garmin.pro`, `app/src/main/res/values/strings_garmin.xml`,
the test `app/src/test/.../dictate/garmin/GarminMemoTest.kt`, and this note.

## How it works

- `GarminMessageReceiver` (manifest) and the SDK listener in `GarminBridge` both hand watch
  messages to `MemoAssembler`, which writes audio straight to private storage. The watch deletes
  its copy only after the phone answers that the whole memo is stored.
- `MemoTranscribeJob` (a system job, one per memo) boosts the audio when asked, calls the
  unchanged `wear/PhoneTranscriber`, and applies the optional "memo style" prompt. Network
  failures are retried by the system.
- `MemoNotifier` shows one reminder per memo. While the phone is locked it carries no memo text
  at all, whatever the lock-screen setting.
- `MemoUnlockCard` floats over the screen after unlocking (setting, off by default). It needs
  Dictate's accessibility service, like the floating button.

## Privacy

- Memos and audio live in `noBackupFilesDir/garmin_memos`: never in cloud backup or device
  transfer, removed with the app. Settings are in their own SharedPreferences, also not backed up.
- Nothing is sent anywhere but the transcription provider (and the rewording provider when
  automatic rewording or "Tidy into a short note" is on).
- Notifications are marked local-only, but Garmin Connect's own smart notifications can still
  mirror them to the watch. Turn Dictate off there if that is not wanted.
- The message receiver has to be exported for Garmin Connect, so another app on the phone could
  send it fake memos. It accepts only audio of limited size from the Voice Memo app id.
