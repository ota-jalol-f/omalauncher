# Какой Linux внутри (исследование 2026-12-20, решение за пользователем)

Вывод: дистрибутив не влияет на доступ к железу. Им управляют движок (proot/Burrow), сборка Mesa и композитор.
Сначала видеокарта и передача кадров, потом проба Debian 13 рядом с Arch. Ubuntu не брать.

## Репозитории под ARM64 (индексы скачаны 2026-12-20)

- Arch Linux ARM: 13 649 пакетов; 13 052 из 13 270 общих той же версии, что в Arch для ПК. Порт неофициальный.
  Нет blender, obs-studio, wine, handbrake. Chrome, VS Code, Claude Desktop есть в AUR для aarch64.
- Debian 13: 68 997 пакетов, есть blender, obs-studio, wine; Firefox ESR и Chromium обычными пакетами. Mesa 25.0, glibc 2.41.
- Ubuntu 26.04: 74 484 пакета, но Firefox, Thunderbird и Chromium — заглушки snap, а snap без systemd не работает.
- Официальные .deb для arm64: Chrome, VS Code, Cursor, Claude Desktop. Discord, Slack, Spotify, Zoom под ARM не нашлись (по AUR).
- Steam: у Valve есть клиент ARM64 (бета), xdesx запускает его с FEX и Proton.

## Железо

- Виртуалка Android (приложение «Терминал») на Snapdragon 8 Elite Gen 5 не работает: чип не умеет non-protected VM.
- У лаунчера ускорение уже есть: Turnip (KGSL) + zink, включается в настройках Linux. На Adreno 840 у нас не проверено.
- Кадры Linux-окон идут через процессор (`wl_shm`). Программы только под X11 без Xwayland не откроются.
- Chromium и Electron ищут видеокарту через /dev/dri и PCI, в proot их нет. xdesx подставляет libdrm и узел renderD128,
  декодер видео отдаёт через VA-API → MediaCodec (GPL-3: смотреть подход, код не брать).

## Цена перехода

- Привязка к pacman: Bootstrap, Pacman, Mirrors, SystemUpdates, GpuDrivers, Gpu, Aur (~1570 строк), часть виджетов автора,
  подсказки агентам. Библиотеки Mesa собраны под glibc из Arch.
- После перехода обновления автора вливать заметно труднее.
