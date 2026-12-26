You are an expert Android developer and open-source software architect. Your task is to write the complete, clean, and robust codebase for a standalone, open-source Android application designed to assist the visually impaired by providing real-time local scene descriptions and interactive spatial Q&A.

### Core Requirements & Functional Specifications

1. Tech Stack & Simplicity:
   - Use standard native Android development practices (Kotlin, Jetpack Compose, and Coroutines) with a clean, decoupled architecture (MVVM).
   - Keep the project structure clean, modular, and easy to maintain so it can be easily published as an open-source template.

2. Camera & Shutter Interaction:
   - Implement CameraX for full-screen camera preview and image capture.
   - The user should be able to trigger a snapshot by touching *anywhere* on the screen or via a dedicated hardware/virtual button.
   - Trigger an immediate audio feedback cue (shutter click sound or short beep using Android `ToneGenerator`) upon a successful capture.

3. On-Device Vision-Language Model (VLM) Processing:
   - Integrate a lightweight on-device vision-language model runtime (e.g., MediaPipe GenAI or a mobile `llama.cpp` JNI wrapper supporting GGUF multimodal models like SmolVLM2 or Qwen-VL variants) that runs entirely offline.
   - The captured image and a structured prompt must be sent to the local model to analyze the environment.
   - The analysis must identify:
     - General setting (e.g., indoor room, outdoor crossroads, escalator, corridor).
     - Key objects, obstacles, and exits (doors, windows, tables).
     - Estimated relative distances and spatial directions from the user (e.g., "table 3 meters ahead", "closed door 2 meters on the left").

4. Text-to-Speech (TTS) Output:
   - Pass the model's text description directly into the native Android `TextToSpeech` engine to read the environmental breakdown aloud automatically.

5. Interactive Speech-to-Text (STT) & Contextual Q&A:
   - Provide an accessible mechanism (e.g., press-and-hold microphone button or voice trigger) to capture follow-up questions using Android's built-in `SpeechRecognizer` API (offline-capable where available).
   - Feed the transcribed speech query back into the local LLM, maintaining context from the *last recorded image*, so the user can ask clarifying questions (e.g., "Where is the glass located exactly?", "Is the door locked or open?").
   - Read the answer back using the TTS engine.

6. Deliverables:
   - Provide the complete project file tree structure.
   - Write fully implemented key source files:
     - `MainActivity.kt` (UI layout with Jetpack Compose, touch-anywhere gesture handling).
     - `CameraViewModel.kt` (handles CameraX lifecycle and bitmap conversion).
     - `VlmEngine.kt` (manages local model initialization, image tensor conversion, and multi-turn prompt generation).
     - `TtsSttManager.kt` (encapsulates Android `TextToSpeech` and `SpeechRecognizer` logic).
   - Include a clear `README.md` detailing dependencies, how to bundle the local GGUF/Task model file into `assets/`, and instructions for building the standalone APK.
