# TinyASR (experimental offline Chinese input)

In Settings → voice and pet size, select TinyASR Chinese (offline). The initial
download is approximately 39 MB (35.5 MiB ASR + 1.85 MiB Silero VAD); the model
is stored privately, checked by SHA-256 and not included in the base APK.
The existing System / cloud option remains the default. Selecting TinyASR never
uploads microphone audio to a recognition service. Switch back explicitly if
your recording is not recognized. Only final recognition is submitted through
the existing input path; provisional text is displayed but never executes a task.
Audio file attachments still use the existing transcription engine.

Source and weights: dkaraush/tinyasr commit
ded454fb883c967cbb970a866170ada4b7f85fc9 (Apache-2.0, checked against upstream).
The VAD is MIT. Android arm64 build requires Rust (edition 2024) with the
aarch64-linux-android target; the daily workflow sets up Rust automatically.
Build locally with rustup target add aarch64-linux-android before Android Gradle.
The bridge uses 16 kHz mono PCM, a bounded queue, VAD and final beam search.
Real phone accuracy, warm/cold latency and peak memory remain to be measured.
