# Эхо ассистента на внешнем мониторе — исследование (2026-12-21)

## Проблема
Платформенный AEC (VOICE_COMMUNICATION + AcousticEchoCanceler) работает в DSP Qualcomm и берёт
опорный сигнал только для своих выходов (динамик, наушник, SCO). На HDMI/DP, USB-аудио и обычно
A2DP опоры у него нет — ассистент слышит себя. Свой TTS-сигнал у нас есть целиком, значит нужен
программный AEC с нашей опорой.

## 1. Библиотеки
| Вариант | Лицензия | Качество | Задержка |
|---|---|---|---|
| **WebRTC AEC3** через freedesktop `webrtc-audio-processing` 2.1 (код WebRTC M131) | BSD-3 + `webrtc/PATENTS` (бесплатный патентный грант Google, отзывается при патентном иске); внутри pffft (FFTPACK-стиль), rnnoise (BSD), fft.c (permissive); abseil — Apache-2.0. GPL нет | лучший из открытых: линейный фильтр + нелинейный подавитель остатка, ловит double-talk | **свой оценщик задержки** до ~512 мс (5 matched-фильтров × сдвиг 24 + окно 32 субблока по 4 мс) |
| WebRTC AECM (`mobile_mode=true`, та же либа) | та же | заметно слабее, нужен точный внешний delay | только внешняя оценка |
| SpeexDSP `speex_echo_*` | BSD-3 (Xiph) | линейный MDF; нелинейность и остаток — только через `speex_preprocess` (ECHO_STATE); долго сходится (Linphone держит форк ради save/restore состояния) | **оценщика нет**: опору выравниваем сами, хвост должен покрыть задержку+комнату |
| `sonora-aec3` (Rust-порт AEC3, docs.rs) | не проверена | порт, свежий | как AEC3 |
| Нейросетевые (DTLN-aec и пр.) | разные | тяжелее, не нужно | — |

RNNoise/DeepFilterNet — шумодавы, не AEC.

Сборка `webrtc-audio-processing` (проверено по исходникам v2.1, git master d0569cf):
- meson ≥ 0.63, C++17; в `meson.build` есть ветка `host_system == 'android'` (`-DWEBRTC_ANDROID -DWEBRTC_LINUX`, `liblog`);
  для aarch64 сама ставит `WEBRTC_ARCH_ARM64 WEBRTC_HAS_NEON`.
- abseil 20240722 берётся meson-wrap'ом (`subprojects/abseil-cpp.wrap`, порт wrapdb, без CMake) — старая
  проблема кросс-сборки под Android (issue #11, шаг CMake abseil) к этому пути не относится.
- Опции: `-Dgnustl=disabled -Dneon=enabled -Ddefault_library=static --buildtype=release`.
- Исходники ~5 МБ, 220 .cc (AEC3 — 62). Размер: весь APM — порядка 1–2 МБ .so; статикой в наш JNI-.so с
  `--gc-sections` (+LTO) меньше. **Точную цифру не мерил**: в этой сессии скачивание meson заблокировал auto mode — меряем первой сборкой.

## 2. Как подавать опору
API (float, деинтерлив, отсчёты в [-1, 1], кадр строго 10 мс):
`ProcessReverseStream(ref, cfg, cfg, ref)` — что играем; `ProcessStream(mic, cfg, cfg, out)` — микрофон.
`set_stream_delay_ms(d)` для AEC3 — только **начальная подсказка** (`SetAudioBufferDelay` → начальная задержка
render-буфера), дальше задержку уточняет собственный matched-filter.

- Частота: 16 кГц mono на обоих концах (TTS у нас уже 16k, AudioRecord RATE=16000) → AEC3 работает одной
  полосой, самый дешёвый режим; кадр 160 отсчётов. 48k даёт разбиение на полосы и лишний CPU без пользы для ASR.
- Сейчас AudioBus читает кадрами 512 (32 мс, под Silero) → порезать на 160 для APM, собрать обратно в 512 для VAD.
- Задержка HDMI/DP 100–300 мс + буфер AudioTrack + обработка внутри монитора. Предел AEC3 ~0,5 с; render-очередь APM —
  100 кадров (1 с), излишек render-вызовов детектится (`max_allowed_excess_render_blocks = 8`). Отсюда правило:
  **нельзя скармливать фразу TTS в ProcessReverseStream целиком в момент `write()`** — переполнение и неверная задержка.
- Надёжная схема («pull в потоке захвата», один поток, вызовы строго 1:1):
  1. Всё, что пишем в AudioTrack (TTS, и звук Linux через SoundCard/AudioBridge — он тоже наш), параллельно кладём в
     кольцевой буфер опоры с номером кадра AudioTrack (сумма записанных кадров).
  2. Поток захвата на каждые 10 мс: `AudioRecord.getTimestamp(ts, TIMEBASE_MONOTONIC)` → время захвата кадра;
     `AudioTrack.getTimestamp()` → (framePosition, nanoTime) → какой кадр опоры звучал в этот момент.
  3. Берём 160 отсчётов опоры **с запасом 20–40 мс раньше** (опора обязана опережать эхо — AEC каузален; недостающую
     задержку монитора AEC3 найдёт сам), нули, если ничего не играет. Затем `ProcessReverseStream`, потом `ProcessStream`.
  4. Смещение пересчитывать в начале фразы; дрейф часов DP-приёмника и микрофона внутри фразы отслеживает AEC3.
- Альтернатива попроще (как в libwebrtc): render-вызовы в потоке воспроизведения мелкими кусками по 10 мс в темпе
  `WRITE_BLOCKING`, capture — в своём потоке (APM потокобезопасен). Работает, если буфер AudioTrack + выход < ~400 мс;
  при большом буфере HDMI упирается в предел оценщика.

## 3. Как делают другие
- libwebrtc Android SDK: `JavaAudioDeviceModule.builder().setUseHardwareAcousticEchoCanceler(false)` → включается
  программный AEC в APM; исторически на Android это AECM, т.к. AEC3 на слабых телефонах дорог (discuss-webrtc).
  Twilio и 100ms советуют программный AEC на устройствах, где аппаратный «есть, но не работает».
- Linphone (mediastreamer2 + плагин mswebrtc): WebRTC AECM на Android, Speex как запасной; отзыв пользователей
  «AECM лучше speex на порядок»; ветка `feature/AEC3` (дек. 2024) и доработки оценки задержки в фильтре AEC.
- PJSIP 2.13+: бэкенд WebRTC AEC3 (PR #2722, включая Android) рядом с Speex и аппаратным AEC.
- PipeWire `module-echo-cancel` (Linux-десктоп) — AEC3 из этой же `webrtc-audio-processing`; это эталон связки
  «sink-опора + source-микрофон» для сравнения.
- Внутренние тесты команды WebRTC: эхо с AEC3 встречается в 5 раз реже, чем с legacy AEC.

## 4. Официальная опора в Android — нет
- `MediaRecorder.AudioSource.ECHO_REFERENCE` (1997) — `@SystemApi`, нужен `CAPTURE_AUDIO_OUTPUT` (signature|privileged).
- `AudioPlaybackCapture` (MediaProjection + диалог согласия) — ловит чужие USAGE_MEDIA/GAME, точной временной
  привязки к выходу не даёт; свой сигнал нам и так известен. Может пригодиться позже как опора для **чужой** музыки.
- Вывод: для HDMI/USB/A2DP программный AEC с нашей опорой — единственный путь без root.

## 5. Рекомендация
1. **Библиотека**: `webrtc-audio-processing` 2.1 (AEC3), статикой. Speex — не брать (нет оценщика задержки, хуже на
   нелинейном эхе). В «О программе» — тексты BSD-3, PATENTS, Apache-2.0 (abseil).
2. **Сборка**: скрипт `tools/build-webrtc-apm.sh` в проекте: meson cross-file
   ```
   [binaries] c/cpp = $NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang(++)
              ar = llvm-ar, strip = llvm-strip
   [host_machine] system='android' cpu_family='aarch64' cpu='armv8' endian='little'
   ```
   → `.a` + заголовки в `app/src/main/cpp/third_party/webrtc-apm/arm64-v8a/` (tarball abseil положить рядом —
   сборка без сети). В CMake: `add_library(webrtc_apm STATIC IMPORTED)`, новая `libechocancel.so` (C++ обёртка + JNI,
   `c++_static`, `-Wl,--gc-sections`). Наши остальные .so на C — конфликта libc++ нет.
3. **Конфиг APM**: `echo_canceller.enabled=true, mobile_mode=false`, `high_pass_filter.enabled=true`, NS/AGC выкл
   (Silero и ASR их не требуют; при желании NS level=kLow). `StreamConfig(16000, 1)`.
4. **Переключение по маршруту**: `AudioTrack.getRoutedDevice()` + `OnRoutingChangedListener`.
   Динамик/наушник/SCO → как сейчас (VOICE_COMMUNICATION + платформенный AEC). HDMI, USB, DOCK, A2DP/BLE →
   источник VOICE_RECOGNITION (или UNPROCESSED, если `PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED`), платформенный AEC
   выкл (его нелинейная обработка до AEC3 мешает линейному фильтру), включаем AEC3. При смене маршрута — `Initialize()`.
5. **CPU**: AEC3 16 кГц mono с NEON — оценка 0,1–0,3 мс на кадр 10 мс на большом ядре (1–3 % ядра; NEON-оптимизации
   дали ×8 по сложности). Не мерил — замерить на Xiaomi 17 Ultra.
6. **Подводные камни**:
   - опора отстаёт от эха → нулевое подавление (всегда сдвиг с запасом);
   - пропуски render-кадров / пачки → сброс оценщика задержки (держать 1:1, нули в тишине);
   - первые 0,5–1 с фразы AEC3 сходится: в начале TTS барж-ин делать менее чувствительным;
   - громкий монитор → клиппинг микрофона → нелинейное эхо: следить за уровнем;
   - контроль: `GetStatistics()` → `delay_ms`, `echo_return_loss_enhancement` в лог; проверить на HDMI задержку 100–300 мс;
   - чужой звук (Android-приложения на мониторе) опорой не покрыт — это отдельная задача.

## Источники
- https://www.freedesktop.org/software/pulseaudio/webrtc-audio-processing/ (версии, лицензия)
- https://gitlab.freedesktop.org/pulseaudio/webrtc-audio-processing (исходники: meson.build, PATENTS, NEWS, aec3_common.h, render_delay_buffer.cc)
- https://gitlab.freedesktop.org/pulseaudio/webrtc-audio-processing/-/issues/11 (старая проблема abseil при кросс-сборке под Android)
- https://tracker.debian.org/media/packages/w/webrtc-audio-processing/copyright-1.3-3
- https://webrtc.googlesource.com/src/+/HEAD/PATENTS ; https://webrtc.googlesource.com/src/+/main/api/audio/echo_canceller3_config.h
- https://webrtc.googlesource.com/src/+/main/media/engine/webrtc_voice_engine.cc
- https://groups.google.com/g/discuss-webrtc/c/I-M3hPdAAGw (AECM на Android) ; https://groups.google.com/g/discuss-webrtc/c/msB505iHy2U (AEC3 на Android, CPU)
- https://groups.google.com/d/msg/discuss-webrtc/BN7occsKDFg/fO1_uLbzEgAJ (запуск AEC3, «в 5 раз меньше эха»)
- https://codereview.webrtc.org/2834073005/ (NEON для AEC3, ×8)
- https://twilio.github.io/twilio-voice-android/docs/6.7.0/com/twilio/voice/DefaultAudioDevice.html
- https://lists.gnu.org/archive/html/linphone-developers/2021-07/msg00013.html ; https://gitlab.linphone.org/BC/public/mswebrtc/-/branches/all
- https://docs.pjsip.org/en/2.16/specific-guides/audio/aec.html
- https://docs.pipewire.org/page_module_echo_cancel.html
- https://developer.android.com/reference/android/media/MediaRecorder.AudioSource (ECHO_REFERENCE, CAPTURE_AUDIO_OUTPUT)
- https://docs.rs/crate/sonora-aec3/latest
