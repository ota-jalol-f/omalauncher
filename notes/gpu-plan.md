# Железо телефона для Linux-программ без root — план (2026-12-20)

Цель пользователя: запускать на телефоне программы с компьютера так, чтобы они по-настоящему использовали железо.

## Что уже есть

- Turnip (KGSL) + zink, включается в настройках Linux (`linux/Gpu.kt`, `GpuDrivers.kt`), для Adreno 6xx и новее.
  На Adreno 840 у нас не проверено.
- lfdevs/mesa-for-android-container выпускает полную Mesa с поддержкой Adreno 840 для Arch arm64 (27.0.0-devel-20261129-r1, 2026-12-05).
- В закреплённом Burrow есть `src/dri.c`: узел `/dev/kgsl-3d0` виден программам как `/dev/dri/renderD128` (226:128).
  От лаунчера нужны дерево PCI/sysfs и привязки (`tests/DRI.md`). В proot этого нет, поэтому шаг 2 делаем на Burrow.

## Шаги

1. [x] Замер на телефоне (ниже). Батарею и Claude Desktop не мерили.
2. [x] Браузеры видят видеокарту (Electron не проверен): узел render и дерево PCI через Burrow; проверка по `chrome://gpu` и WebGL.
3. [x] Кадры без процессора (одна копия внутри видеокарты остаётся): `zwp_linux_dmabuf_v1` в композиторе. Сначала импорт dma-buf и один проход GPU в лаунчере,
       потом по возможности прямой показ через `AHardwareBuffer`. Проверить, какие буферы Turnip отдаёт и принимает.
4. [x] Видео через декодер телефона: VA-API → MediaCodec (`notes/todo.md`). Осталось: Chromium из Arch ARM умеет только V4L2.
5. [ ] Xwayland: старые программы под X11, Wine.
6. [ ] Программы и игры x86: FEX, Steam ARM64 и Proton. Потом звук с малой задержкой, микрофон, камера.

Дистрибутив остаётся Arch: ни один из шагов Debian не требует. Вернуться к вопросу, если не хватит пакетов
(Blender, OBS, Wine) или станут ломаться обновления.

## Замеры 2026-12-20 (Xiaomi 17 Ultra, Adreno 840, Burrow, Chromium 159, окно на виртуальном мониторе)

Без браузера всё уже на видеокарте: Turnip (Vulkan 1.4) и zink (OpenGL 4.6).

| Chromium, тяжёлый шейдер WebGL 1280×720 | кадров/с | ядер процессора |
|---|---|---|
| процессор (SwiftShader) | 1,1 | 6,8 |
| `--use-angle=vulkan`, нынешняя Mesa | 21,6 | 0,42 |
| без ключей, узел render + Mesa 27 (kgsl) | 18,4–18,9 | 0,44 |

- Без ключей и узла WebGL нет совсем: «Failed to find drm render node path».
- Узел `/dev/dri/renderD128` сделан (`linux/RenderNode.kt`), libdrm его находит. С нынешней Mesa процесс видеокарты Chromium
  падает (код 11): системная libgallium 26.3.2 вместе с нашей 26.2.4. Поэтому узел включается, только когда
  стоит Mesa с `kgsl_dri.so`.
- Mesa 27 от lfdevs (`mesa-27.0.0-devel-20261129-r1`, archlinux_arm64): GBM на kgsl даёт Adreno 840, но EGL под Wayland
  падает на llvmpipe, потому что композитор не предлагает dmabuf. Её Turnip просит `libdisplay-info.so.3`.
- WebGPU пока без видеокарты.

Готово в тот же день (сборка .12): узел, Mesa 27 и dmabuf ставятся и включаются сами. Chromium без ключей: 0 буферов
`wl_shm`, все кадры dma-buf; шейдер выше — 30 кадров/с на zink против 20–22 на kgsl (kgsl отдаёт кадры через память);
WebGL Aquarium 15 000 рыб — 60 кадров/с, лаунчер 6 % ядра. Подводные камни:

- импорт dma-buf в драйвер Android падал с `VK_ERROR_INVALID_EXTERNAL_HANDLE`, пока передавали
  `VkMemoryDedicatedAllocateInfo` с буфером;
- без `MESA_LOADER_DRIVER_OVERRIDE` Mesa 27 падает в OpenGL под Wayland; zink не умеет GBM;
- `ptrace` приложениям запрещён, gdb в гостевом Linux не работает.

Осталось: Claude Desktop, видео через декодер, WebGPU, прямой рендер в `AHardwareBuffer` без последней копии, Mali.

## Ориентиры из xdesx (Xiaomi 15 Ultra, Adreno 830, WebGL Aquarium, 20 000 рыб)

Turnip 15–16 кадров/с, драйвер Qualcomm через libhybris 20. Драйвер Qualcomm — возможный шаг после третьего.
xdesx под GPL-3: берём подход, код свой. Burrow остаётся отдельной программой со своей лицензией.

## Проверки

Эмулятор не подходит: там нет Adreno, а ARM-Linux не запускается. Шаги 1–6 проверяются на телефоне.
