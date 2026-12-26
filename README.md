# GrueVision

An Android app that tells visually impaired people what is in front of them. It takes a photo, describes it with an AI model running on the phone, and reads the description aloud. You can then ask questions about the photo by voice.

Photos never leave the phone: the app has no internet permission.

> **Safety:** GrueVision makes mistakes. Distances are estimated from a single photo, and obstacles can be missed. It adds to a cane, a guide dog or other mobility aid, and does not replace one.

## Using it

| To | Do this |
|---|---|
| Take a photo and hear it described | Touch anywhere on the camera view, or press **volume down** |
| Ask about the last photo | Hold the yellow **Ask** button and talk, or tap it and talk. Or hold **volume down** and talk |
| Hear a fuller description | Press **More detail** |
| Hear the last answer again | Press **Repeat** |
| Stop | Press **Stop**, or take a new photo |

With TalkBack on, double-tap instead of tapping. Volume up still works normally. To turn the volume down, leave the app first.

A soft tick means the app is still thinking.

## What you need

- A 64-bit ARM phone with Android 12 or later and at least 8 GB of memory.
- About 6 GB of free storage while installing, and 3 to 4 GB afterwards.
- An offline English voice and offline English speech recognition. Most phones have both. If not, download them once in the phone's text-to-speech and voice input settings.

If the phone has no offline speech recognition, Android may use its ordinary recognizer for spoken questions, and that service can send the recording to its provider. Photos are not affected.

## Installing

1. Copy the APK to the phone and open it. Allow installation from that source when Android asks.
2. On a computer or the phone, download `gemma-4-E2B-it.litertlm` (2.6 GB) from [litert-community/gemma-4-E2B-it-litert-lm](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm). Put it in the phone's Download folder.
3. Open GrueVision, allow the camera and microphone, press **Choose model file**, and pick that file.
4. When the app says it is ready, delete the copy in Download to free the space.

App updates keep the model, as long as they are signed with the same key. Uninstalling removes it.

Developers can skip the picker:

```
adb push gemma-4-E2B-it.litertlm /sdcard/Android/data/app.gruevision/files/
```

## Building the APK

You need JDK 17 or later and the Android SDK (platform 36). Android Studio includes both.

```
./gradlew testDebugUnitTest assembleRelease
```

On Windows, use `gradlew.bat`. The APK is written to `app/build/outputs/apk/release/`.

### Signing

Android only accepts an update signed with the same key as the installed app. To use your own key, create `keystore.properties` next to this file:

```
storeFile=gruevision.jks
storePassword=...
keyAlias=gruevision
keyPassword=...
```

Without that file, the build uses the debug key of the computer it runs on. Git ignores the key and this file. Back both up, and never publish them.

## How it works

```
app/src/main/java/app/gruevision/
  MainActivity.kt        Screen, touch and volume keys, permissions
  CameraViewModel.kt     CameraX, and turning a capture into an upright JPEG
  AssistantViewModel.kt  The conversation: photo, description, question, answer
  VlmEngine.kt           The model, on LiteRT-LM
  TtsSttManager.kt       Text-to-speech, speech recognition and sounds
  ModelStore.kt          Copying and finding the model file
  SentenceChunker.kt     Splits the answer so speech starts early
  SceneModel.kt          The interface between the app and the model
  GrueVisionApp.kt       Creates the parts above
app/src/main/res/values/strings.xml   All texts, including the model's instructions
```

- **Speed.** The model runs on the graphics processor. If that fails, it runs on the CPU, which is slower. If the graphics driver crashes the app twice, the app stays on the CPU until the next app version.
- **Photo sharpness.** `VISUAL_TOKENS` in `VlmEngine.kt` sets how closely the model looks. 280 is a compromise; 560 reads small text better but takes longer.
- **Another model.** Any `.litertlm` model that accepts images can be tried. For another runtime, such as llama.cpp, implement `SceneModel`.

## Adding a language

1. Copy `app/src/main/res/values/strings.xml` to `values-xx`, where `xx` is the language code, for example `values-it`.
2. Translate it. Set `speech_locale`, for example to `it-IT`. Translate the `prompt_` texts too, and add "Answer in Italian." to `prompt_system`.

The app follows the phone's language. No code changes are needed.
