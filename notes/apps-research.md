# Программы для Linux на телефоне: ARM64, x86-эмуляция, Flatpak, магазин (исследование 2026-12-21)

Главное: дистрибутив почти ничего не решает. Решают три вещи: Flathub aarch64 (через flatpak без пространств
имён), box64/FEX через уже готовый хук движка `-x`, и свой магазин поверх pacman + Flathub.

## Что есть на телефоне (adb, 2026-12-21)

- Ядро 6.12-android16, страница 4 КБ (`getconf PAGESIZE` = 4096), стек на `0x7fcf8b7000`, то есть адресное
  пространство 39 бит (512 ГБ). Это важно для x86-эмуляции, см. ниже.
- В движке уже есть `-x X86_INTERPRETER` (bench/burrow-src/src/trap.c:1161): execve x86_64/i386 ELF уходит в
  заданный интерпретатор (FEX или box64), binfmt_misc и root не нужны.

## 1. Кто даёт официальные сборки linux-arm64

| Программа | Официально arm64 | Flathub aarch64 | ALARM / AUR aarch64 |
|---|---|---|---|
| Telegram Desktop | нет: сайт и релиз 7.5.3 только `td-setup-linux-x64` | да (org.telegram.desktop) | ALARM extra 6.8.2 (отстаёт) |
| VS Code | да: .deb/.rpm/.tar.gz Arm64, apt packages.microsoft.com | да | AUR visual-studio-code-bin |
| Google Chrome | да с лета 2026 (v150+), apt dl.google.com, arm64.deb | да | AUR google-chrome 159 (arm64.deb) |
| Firefox | да с Firefox 136 (03.2025), tarball + Mozilla APT | да | ALARM firefox |
| Obsidian | да: AppImage AArch64 | да | AUR obsidian |
| Signal | бета ARM64 (deb + AppImage), 2026 | да | ALARM signal-desktop |
| Element | да: apt packages.element.io (arm64.deb) | да | — |
| Zed | да | да | AUR zed-bin |
| JetBrains IDE | да: отдельный tar.gz для ARM64, Toolbox ARM64 | да (IDEA CE) | AUR |
| LibreOffice, OnlyOffice, GIMP, VLC, Krita | (открытые) | да | ALARM / есть |
| Discord | нет | нет | только неофициальный Legcord (AUR legcord-bin aarch64) |
| Slack | нет (arm64 только Windows) | нет | нет |
| Zoom | нет, «планов нет» (11.2025) | нет | нет |
| Spotify | нет | нет | нет |
| Steam | натив ARM64 не опубликован; x86 Steam + FEX (snap Canonical, stable 2026) | нет | нет |

Итог: из списка без x86-эмуляции не обойтись только Discord, Slack, Zoom, Spotify, Steam. Остальное нативно.

Подсчёт Flathub по индексам репозитория (summaries, 2026-12-21): 3633 программ для aarch64 из 4224 для
x86_64, около 86%. Нет в основном проприетарных (Discord, Slack, Zoom, Spotify, Steam, Edge).

Источники: https://desktop.telegram.org/ , https://github.com/telegramdesktop/tdesktop/releases ,
https://archlinuxarm.org/packages/aarch64/telegram-desktop , https://code.visualstudio.com/docs/setup/linux ,
https://blog.google/chromium/bringing-chrome-to-arm64-linux-devices/ ,
https://www.omgubuntu.co.uk/2026/07/chrome-arm64-linux-available/amp ,
https://news.slashdot.org/story/25/03/04/2215249/firefox-136-released-with-vertical-tabs-official-arm64-linux-binaries ,
https://obsidian.md/download , https://forum.pine64.org/printthread.php?tid=20349 (бета Signal ARM64),
https://element.io/download , https://www.jetbrains.com/help/idea/installation-guide.html ,
https://devforum.zoom.us/t/please-add-linux-aarch64-support/79661 ,
https://community.spotify.com/t5/Live-Ideas/arm64-support/idi-p/6551110 ,
https://support.discord.com/hc/en-us/community/posts/360057763132-Linux-client-for-AArch64 ,
https://www.thurrott.com/cloud/303850/slack-launches-arm64-version-in-beta ,
https://itsfoss.com/news/arm64-steam-snap-goes-stable/ ,
https://www.techpowerup.com/353418/valve-confirms-steam-for-linux-isnt-officially-supported-on-arm-chips ,
AUR PKGBUILD `arch=` (aur.archlinux.org/cgit/aur.git/plain/PKGBUILD?h=<имя>), https://dl.flathub.org/repo/summary.idx

## 2. x86_64 на aarch64: box64 и FEX

**box64** (MIT, https://github.com/ptitSeb/box64). Динамический перекомпилятор x86_64 → ARM64, а системные
библиотеки не эмулирует, а подменяет родными aarch64 («wrapped libs»). В src/wrapped есть: libc, libGL, EGL, GLESv2,
vulkan, wayland-client/cursor/egl, xkbcommon, gtk3, gdk, glib/gio, cairo, pango, nss3/nspr4 (Chromium/Electron),
pulse, libasound, libva, libdrm, gbm, gstreamer, SDL2/3, dbus, udev, systemd, cups, а также androidsupport и termuxexec.
Значит x86-программа рисует через нашу родную Mesa (Turnip/KGSL) и наш Wayland без «тонкой прослойки».
- Отдельный x86-rootfs не нужен: нужны x86-версии только тех библиотек, что не обёрнуты (box64 несёт libstdc++/libgcc;
  Electron-программы несут свои .so).
- Готовые профили в system/box64.box64rc: discord, spotify, zoom, signal-desktop, cursor (VS Code-форк),
  DesktopEditors (OnlyOffice), weixin, steam/steamwebhelper. Для Electron: BOX64_NOSANDBOX=1 (`--no-sandbox`),
  BOX64_INPROCESSGPU=1 (`--in-process-gpu`), DYNAREC_STRONGMEM.
- Android: есть цель сборки `-D SD8EG5=1` (Snapdragon 8 Elite Gen 5) и `-DBAD_SIGNAL=ON` для ядер «Linux + Android».
  Без root работает в Termux/proot: Box64Droid, termux-box, Winlator, mobox (Turnip + Zink/DXVK на Adreno).
  Минус в proot: Box64Droid предупреждает о нестабильности в proot по сравнению с chroot.
- Скорость: dynarec в 5–10 раз быстрее интерпретатора; на «тяжёлом» Electron ощутимо медленнее натива, но
  UI-часть идёт через родные библиотеки. Кэш кода DynaCache в ~/.cache/box64 (до 2 ГБ).

**FEX-Emu** (MIT, https://github.com/FEX-Emu/FEX). Точнее эмулирует x86 (32 и 64 бит), спонсирует Valve, основа
Steam на ARM (Steam Frame, Steam snap Canonical). Минусы для нас:
- Нужен полный x86_64 RootFS (FEXRootFSFetcher качает образ squashfs/erofs; без FUSE его надо распаковать в каталог).
- Родные библиотеки подключает только через «thunks» (GL, Vulkan; Wayland и прочее идёт из x86 rootfs) — значит в x86
  rootfs нужна своя x86-Mesa или настроенные thunks на нашу aarch64-Mesa.
- Android официально не цель: «Android is not a target and will never be». Причина — FEX делает системные вызовы
  напрямую (`svc #0`), Android seccomp даёт SIGSYS (https://wiki.fex-emu.com/index.php/FAQ). У нас движок и так
  перехватывает все вызовы, так что это решаемо, но каждый новый вызов FEX надо пропустить через движок.
- 39-битное адресное пространство: проблема FEX с резервированием 128 ТБ касается только VA≥48 бит
  (https://gist.github.com/Sonicadvance1/8c55565b2dbbbaef79bde800e40835d9), у нас 39 бит — её нет. x86-программы,
  ждущие 47-битные адреса, получают меньшее пространство; box64 на Android с этим живёт (Winlator).

Вывод: для «скачал x86-программу — запустил» лучше **box64** (меньше места, родная Mesa/Wayland, профили для
Discord/Spotify/Zoom/Slack-подобных Electron). FEX оставить для Steam/Proton и игр. Движку оба подходят через `-x`.

Источники: https://github.com/ptitSeb/box64/blob/main/docs/COMPILE.md , docs/USAGE.md , system/box64.box64rc ,
https://github.com/Ilya114/Box64Droid , https://github.com/olegos2/termux-box ,
https://github.com/cheadrian/termux-chroot-proot-wine-box86_64 , https://phoronix.com/news/fex-2603-released

## 3. Flatpak, AppImage, Snap

**Flatpak** запускает каждую программу через bubblewrap (bwrap): нужны непривилегированные user namespaces или
setuid-bwrap (https://wiki.archlinux.org/title/Bubblewrap). У нас нет ни того, ни другого, но движок сам умеет
то, что делает bwrap (привязки каталогов, свой /proc, /dev, tmpfs). Путь:
- Подменить /usr/bin/bwrap своей обёрткой, которая переводит аргументы bwrap (`--ro-bind`, `--bind`, `--dev`,
  `--proc`, `--tmpfs`, `--symlink`, `--setenv`, `--chdir`, `--args FD`) в привязки движка (или эмулировать
  unshare/mount/pivot_root в самом движке для «root»). Готового решения не нашёл — это наша разработка.
  Flatpak читает путь к bwrap из переменной FLATPAK_BWRAP (используется в его тестах) — проверить.
- Ставить с `--user` (без system-helper и polkit).
- Видеокарта: Mesa во freedesktop-runtime собрана без KGSL. Нужно своё GL-расширение
  (org.freedesktop.Platform.GL.<наше>) с нашей Turnip/KGSL, иначе программы Flathub будут без ускорения.
- Выигрыш большой: 86% Flathub под aarch64, включая Telegram, VS Code, Chrome, Obsidian, Signal, Element, Zed,
  JetBrains, LibreOffice. Одинаково на любом дистрибутиве.

**AppImage**: без FUSE работает `./App.AppImage --appimage-extract-and-run` или `APPIMAGE_EXTRACT_AND_RUN=1`
(`NO_CLEANUP=1` оставляет распакованное). Старые — `--appimage-extract`.
https://docs.appimage.org/user-guide/troubleshooting/fuse.html . Для x86 AppImage сам запускатель тоже x86 —
проще распаковать squashfs по смещению родным unsquashfs и запустить содержимое (через box64, если x86).
Предложение: «Открыть» .AppImage → распаковать один раз в ~/Applications/<имя>, создать .desktop.

**Snap**: нужны snapd, systemd, монтирование squashfs и AppArmor — у нас невозможно. Не поддерживать.

## 4. Arch Linux ARM или Ubuntu/Debian

- Архитектурную проблему (x86-only сборки) смена дистрибутива не решает: Discord, Slack, Zoom, Spotify нет для arm64
  нигде. Решает box64/FEX и Flathub.
- Ubuntu arm64: больше всего фирменных .deb (Chrome, VS Code, Element, Mozilla APT, Signal-бета), но Firefox,
  Chromium, Thunderbird в Ubuntu — заглушки snap, а snap у нас не работает. Брать не стоит (см. notes/linux-distro.md).
- Debian 13 arm64: обычные deb-пакеты Firefox ESR/Chromium, 69 тыс. пакетов, фирменные arm64.deb ставятся как есть.
  Mesa старее, но нам это безразлично: Mesa у нас своя (Turnip/KGSL).
- Arch Linux ARM: свежее, AUR с `-bin` для aarch64 (google-chrome, visual-studio-code-bin, obsidian, zed-bin, legcord).
  Но порт неофициальный, местами отстаёт (telegram-desktop 6.8.2 при 7.5.3 у авторов, жалобы на chromium и
  тулчейн в arch-general, 04.2026). Будущее лучше: Collabora/Valve с 07.2026 делают официальный порт Arch под aarch64
  для Steam Frame (Holo Core), есть ports.archlinux.page/aarch64 — Arch на ARM станет «первого класса».
- Вывод: оставаться на Arch, а «как у всех» получать через Flathub + box64. Debian держать как пробу рядом.

Источники: https://www.collabora.com/news-and-blog/news-and-events/building-an-arch-linux-aarch64-port-for-holo-core.html ,
https://phoronix.com/news/Holo-Core-Experimental-ARM64 ,
https://lists.archlinux.org/archives/list/arch-general@lists.archlinux.org/thread/JZFXSEBNQOE3V64IXSDINMQWQTC4KLFE/ ,
https://archlinuxarm.org/about

## 5. Магазин программ

| Магазин | Лицензия | Источники | Заметки для нас |
|---|---|---|---|
| GNOME Software | GPL-2.0+ | PackageKit (alpm) + Flatpak | нужны системная D-Bus, packagekitd, polkit; ALARM есть |
| KDE Discover | GPL-2/3 | PackageKit + Flatpak | то же; ALARM есть |
| Pamac (Manjaro) | GPL-3.0+ | pacman + AUR + Flatpak | AUR pamac-aur с aarch64; единственный, кто умеет AUR |
| bauh | Zlib | AUR, Flatpak, AppImage, Snap | последняя активность 10.2024 |
| Bazaar | (проверить) | только Flatpak | быстрый, GNOME, Flathub io.github.kolunmi.Bazaar |

- Метаданные: archlinux-appstream-data (версия 20261017, arch `any`) есть и в ALARM, но собрана по x86_64-репозиториям
  Arch — список надо фильтровать по `pacman -Sl` (чего нет в ALARM — прятать или предлагать Flathub/box64).
  Для Flathub — appstream aarch64 из репозитория (ref `appstream/aarch64`).
- PackageKit-alpm исторически слабый (игнорирует хуки, https://bugs.archlinux.org/task/60107).
- Предложение (как App Store, минимум кнопок): свой экран в лаунчере на Kotlin. Источник один на программу в
  порядке: pacman (натив) → Flathub aarch64 → фирменный arm64 (.deb/.tar.gz/AppImage) → x86 через box64 (с меткой
  «через совместимость»). Установка — вызовы pacman/flatpak внутри движка. GPL-магазины не встраивать в APK; если
  нужны, ставить внутрь Linux как отдельные программы.

## 6. Рекомендация: «всё, что работает на Linux, работает здесь»

1. **x86-совместимость через box64** по хуку `-x` движка: собрать box64 под SD8EG5 с BAD_SIGNAL, положить в rootfs,
   включить по умолчанию. Двойной клик по x86-бинарю или скачанному tar.xz (Telegram tsetup) просто запускается.
   Профили box64rc уже покрывают Discord/Spotify/Zoom/Signal/Cursor/OnlyOffice. FEX потом — для Steam/Proton.
2. **Flatpak без namespaces**: обёртка bwrap → привязки движка, `--user`, своё GL-расширение с Turnip/KGSL.
   Даёт 86% Flathub, обновления и один формат для «как у всех».
3. **Открытие скачанного**: .AppImage (распаковать и запустить), .deb/.rpm arm64 (распаковать в /opt или
   переупаковать в pacman), .tar.gz/.tar.xz (найти ELF, проверить архитектуру: aarch64 — натив, x86_64 — box64,
   и предложить нативную замену из pacman/Flathub, если есть: для Telegram это org.telegram.desktop).
4. **Свой магазин** (п.5) поверх pacman + AUR-bin aarch64 + Flathub с AppStream-метаданными.
5. **Веб-версии как PWA** в Chrome arm64 для того, что под эмуляцией тормозит (Zoom, Slack, Discord, Spotify web).
6. Дистрибутив не менять; следить за официальным портом Arch aarch64. Snap не поддерживать.
