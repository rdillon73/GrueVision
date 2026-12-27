# GrueVision

An Android app that takes a photo, describes it with an AI model running on the phone in a style reminiscent of old text-adventure games, and reads the description aloud. You can then ask questions about the photo by voice. Can support visually impaired people in having a better understanding of their surroundings.

Photos never leave the phone: the app has no internet permission.

> **WARNING: research/experimental software.** GrueVision is an ongoing experimental project and it is provided for research purposes only. It is not a commercial product and can miss or misidentify objects and misjudge distances. Never use it on its own, as a substitute for a cane, a guide dog or another aid, or where there may be hazards. It is provided as is, without warranty or liability. Read the full [safety notice and disclaimer](DISCLAIMER.md).

## Using it

The first time, the app shows and reads out a safety notice. Press **I understand**, or hold volume down, to accept it. At every later start it speaks a short warning.

| To | Do this |
|---|---|
| Take a photo and hear it described | Touch anywhere on the camera view, or press **volume down** |
| Ask about the last photo | Hold the yellow **Ask** button and talk, or tap it and talk. Or hold **volume down** and talk |
| Hear a fuller description | Press **More detail** |
| Hear the last answer again | Press **Repeat** |
| Stop | Press **Stop**, or take a new photo |
| Read about the app and its licence | Press the **i** button at the top left |
| Try faster answers on a slow phone | Press **i** and turn on **Faster answers** |

With TalkBack on, double-tap instead of tapping. Volume up still works normally. To turn the volume down, leave the app first.

A soft tick means the app is still thinking.

## What you need

- A 64-bit ARM phone with Android 12 or later and at least 8 GB of memory.
- About 6 GB of free storage while installing, and 3 to 4 GB afterwards.
- An offline English voice and offline English speech recognition. Most phones have both. If not, download them once in the phone's text-to-speech and voice input settings.

If the phone has no offline speech recognition, Android may use its ordinary recognizer for spoken questions, and that service can send the recording to its provider. Photos are not affected.

## Installing

1. Copy the APK to the phone and open it. Allow installation from that source when Android asks.
2. On a computer or the phone, download `gemma-4-E2B-it.litertlm` (2.5 GB) from [litert-community/gemma-4-E2B-it-litert-lm](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm). Put it in the phone's Download folder.
3. Open GrueVision, accept the safety notice, allow the camera and microphone, press **Choose model file**, and pick that file.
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

A photo travels like this:

1. `MainActivity` receives the touch or key press and asks `CameraViewModel` for a photo.
2. `CameraViewModel` returns an upright, reduced JPEG, which `MainActivity` hands to `AssistantViewModel`.
3. `AssistantViewModel` sends it to the model through `SceneModel`, implemented by `VlmEngine`.
4. The text comes back in pieces. `SentenceChunker` joins them into sentences, and `Voice`, implemented by `TtsSttManager`, speaks each one as soon as it is complete.

A question takes the same path from step 3, without a new photo.

### Where to change things

| To change | Look in |
|---|---|
| What the model is told, or how it words distances | `prompt_` texts in `strings.xml` |
| What the app says | `say_` texts in `strings.xml` |
| Buttons and layout | `Screen` in `MainActivity.kt` |
| What happens after a photo or a question | `AssistantViewModel.kt` |
| Model settings, such as answer length | constants at the end of `VlmEngine` |
| The model runtime | implement `SceneModel` and return it from `GrueVisionApp.model` |

### Good to know

- **Distances.** The model says "very close", "a few steps away" or "further away". It gave meters at first, but they were sometimes far off.
- **Speed.** The model runs on the graphics processor. If that fails, it runs on the CPU, which is slower. If the graphics driver crashes the app twice, the app stays on the CPU until the next app version.
- **Photo sharpness.** `VISUAL_TOKENS` in `VlmEngine.kt` sets how closely the model looks. 280 is the most this model file supports. With 140, a computer needed about 40 percent less time for a description, but it left out more details.
- **Faster answers.** The switch in the **i** popup turns on speculative decoding: a small helper guesses several words ahead and the model checks them in one go. It should not change the quality. It is off by default, because it needs more memory and does not help on every phone. If it fails or crashes the app, the app turns it off by itself.
- **Measuring speed.** The **i** popup shows how long the last photo took and which settings were used.
- **Library licences.** The build makes the list behind **Open-source licenses** from the real dependencies. It stops if a library from a new publisher appears, so that someone checks its licence.
- **Another model.** Any `.litertlm` model that accepts images can be tried. For another runtime, such as llama.cpp, implement `SceneModel`.

## Adding a language

1. Copy `app/src/main/res/values/strings.xml` to `values-xx`, where `xx` is the language code, for example `values-it`.
2. Translate it. Set `speech_locale`, for example to `it-IT`. Translate the `prompt_` texts too, and add "Answer in Italian." to `prompt_system`.

The app follows the phone's language. No code changes are needed.

## Copyright and licence

Copyright 2027 by Adsumsoft. Licensed under [CC BY-NC 4.0](https://creativecommons.org/licenses/by-nc/4.0/). The full text is in [LICENSE](LICENSE).

**The project is provided as is, without warranty, and its developers are not liable for any damage arising from its use.** See [DISCLAIMER.md](DISCLAIMER.md) and section 5 of the licence.

In short, you may share and adapt the project for non-commercial purposes, if you credit Adsumsoft, link to the licence and say what you changed. For commercial use, please contact [Adsumsoft](https://adsumsoft.nicepage.io) first.

**Building something with GrueVision?** We would love to hear about it and to be involved. Please open an issue in this repository to tell us about your project. This is a request, not a condition of the licence.

This does not cover work by others: the Gradle wrapper, the libraries the app uses, and the Gemma model, which you download separately. Each has its own licence.
