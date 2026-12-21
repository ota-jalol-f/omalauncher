# Omarchy внутри нашего Linux: исследование (2026-12-21)

Вопрос: можно ли запускать настоящую Omarchy (Arch + Hyprland от DHH) на внешнем мониторе поверх нашего слоя (Burrow, свой
композитор, Mesa на KGSL, D-Bus-службы), почти без изменений. Источник по коду: `github.com/basecamp/omarchy` (переехал в
`omacom/omarchy`), master от 2026-12-20, стабильный пакет `omarchy 4.6.1`.

**Коротко: реально, и у этой идеи уже есть две рабочие реализации.** Omarchy 4 официально собирается под aarch64 на Arch Linux ARM,
и её пакеты лежат в её собственном репозитории. Hyprland умеет работать вложенным, Wayland-клиентом. Главные работы у нас: путь
GBM/EGL для Hyprland на KGSL, замена `systemctl --user` и защита нашей Mesa при обновлениях.

## 1. aarch64, установка, обновления

- Начиная с 4.5 (5–6 ноября 2026) есть aarch64: Apple M1–M3 и MacBook Neo (ставится из macOS рядом с ней, на работе Asahi; своё ядро
  `linux-aurora` и `mesa-aurora`), Snapdragon-ноутбуки, NVIDIA DGX/RTX Spark, Raspberry Pi 4. В `manual/03-omarchy-on.md` и
  `manual/05-mac-support.md`. Новости: https://phoronix.com/news/Omarchy-4.5-Released , https://linuxiac.com/omarchy-4-5-adds-floating-desktop-mode-apple-silicon-support/
- Основа на aarch64 — **Arch Linux ARM**: `default/pacman/aarch64/pacman-stable.conf` содержит `[omarchy]` с
  `https://pkgs.omarchy.org/stable/$arch`, а над ним `[core] [extra] [alarm]` с собственного зеркала-снимка Omarchy
  `https://arm-stable-mirror.omarchy.org/$arch/$repo`. Каналы: stable, rc, edge. По базе с нашим rootfs совпадает.
- В `pkgs.omarchy.org/stable/aarch64/omarchy.db` 527 пакетов, все с aarch64-сборками: `omarchy-4.6.1`, `omarchy-settings`,
  `hyprland-0.57.2`, `aquamarine-0.16.0`, `quickshell-0.3.2`, `walker` (старый), Chromium, ghostty, claude-code и т. д.
- Интересно: в том же репозитории лежат `omarchy-android-tools` («Native Bionic hardware helpers for Omarchy on Android-kernel ARM
  devices», файлы `/usr/lib/loa/loa-sensorhub-bridge` и `loa-thp-launcher`), `mesa-venus-android`, `vulkan-virtio-android` и
  `virglrenderer-android`, собраны 2026-12-07. Значит, сами авторы пробуют Omarchy на устройствах с ядром Android («loa»,
  через virgl/Venus). Это другой путь, не наш (не без root), но за ним стоит следить.
- Установка: с Omarchy 4 «quattro» система ставится **пакетами**. Ставит ISO или установщик для Mac, старого
  `curl | bash` поверх Arch больше нет. Мета-пакет `omarchy` зависит от: hyprland quickshell uwsm xdg-desktop-portal-hyprland
  wireplumber pipewire gnome-keyring networkmanager greetd sway seatd wlroots0.20 … Пользовательские настройки приходят из
  `/etc/skel` (пакет `omarchy-settings`) и `omarchy-provision-user`. Для нас подходит `pacman -S omarchy` в rootfs и затем provision.
- Обновление (`docs/update-process.md`): `omarchy update` = pacman-транзакция → миграции `migrations/*.sh` от пользователя (их 469,
  отметки в `~/.local/state/omarchy/migrations/`) → хуки → перезапуск оболочки. Простой `pacman -Syu` останавливает ALPM-хук
  `00-omarchy-update-guard.hook`.
- Определение платформы: `omarchy-hw-platform` на телефоне (загрузчик Android, без UEFI) вернёт обычный `aarch64`, поэтому
  скрипты для отдельного железа пропускаются.

## 2. systemd

- В 4.x Hyprland запускается **без uwsm, но через systemd --user**. `default/wayland-sessions/omarchy.desktop` →
  `omarchy-system-session start` → `systemctl --user import-environment …` + `systemctl --user start --wait omarchy-hyprland.service`
  (`etc/systemd/user/`, `Type=notify`, `ExecStart=/usr/bin/start-hyprland`, затем `omarchy-session.target` → `graphical-session.target`).
  Переменные по-прежнему читаются из `~/.config/uwsm/env.d/`.
- Конфиг Hyprland теперь на **Lua** (`default/hypr/*.lua`). Автозапуск: `hl.on("hyprland.start")` → `omarchy-launch-shell`,
  `omarchy-system-session finalize` (`dbus-update-activation-environment --systemd`) и т. д. Сам автозапуск от systemd не зависит.
- Насколько глубоко сидит systemd: `systemctl --user` в 44 файлах, системный `systemctl` в 24 командах `bin/`, `journalctl` в 8,
  `loginctl` в 5, `sudo` в 94. Пользовательские службы: `omarchy-crash-watch`, `bt-agent`, `omarchy-fcitx5`, `browser-prewarm`,
  `sleep-lock`, `camera-relay` и др. (`default/systemd/user/`). Системные (устанавливаются, нам не нужны): greetd, plymouth,
  systemd-boot/limine, snapper, mkinitcpio, systemd-oomd, resolved, NetworkManager, power-profiles-daemon, cups, docker.
- Без systemd всё уже проверено: Omdroid запускает `dbus-run-session` → Hyprland напрямую, «Omarchy user units never start».
  Стол, панель и обои работают, отваливаются NetworkManager, polkit и любые вызовы `systemctl` (README, раздел Known limits).
- Настоящий `systemd --user` без PID 1: нужна делегированная ветка cgroup v2 и `/run/systemd/system`. В proot и Termux он не
  поднимается (https://ivonblog.com/en-us/posts/termux-systemd-issues/). Без готовых решений; не советую.
- Замена: `docker-systemctl-replacement` (systemctl.py, EUPL-1.2, есть режим `--user`, читает `~/.config/systemd/user`)
  https://github.com/gdraheim/docker-systemctl-replacement/blob/master/USERMODE.md . Наш вариант лучше: свой маленький
  `systemctl --user` (start/stop/restart/is-active/enable --now/import-environment/show-environment, `Type=notify` через
  `NOTIFY_SOCKET`) поверх тех же unit-файлов, плюс `journalctl` и `systemd-cat`, которые пишут в файл.

## 3. Вложенный Hyprland (aquamarine, бэкенд Wayland)

- Поддерживается: если есть `WAYLAND_DISPLAY`, aquamarine берёт бэкенд Wayland, и logind/seat ему не нужен («Nested without DRM,
  dropping the session», `src/backend/Backend.cpp`). Ещё выходы: `hyprctl output create wayland`. VRR, tearing, прямого вывода в
  scanout и DRM lease во вложенном режиме нет.
- Что aquamarine **обязательно** просит у нашего композитора (`src/backend/Wayland.cpp`, master 2026-12-19): `wl_compositor` v6,
  `xdg_wm_base` v6, `wl_seat` v9, `wl_shm`, **`zwp_linux_dmabuf_v1` v4 с default feedback**. Из `main_device` (dev_t) через
  `drmGetDeviceFromDevId` он находит render node, открывает его и создаёт **GBM-аллокатор** (`CGBMAllocator` на `reopenDRMNode`).
  Без dmabuf v4 и рабочего GBM: «Missing protocols» или «no allocator available».
- Hyprland (`src/render/OpenGL.cpp`): EGL через `EXT_platform_device`, иначе через `KHR_platform_gbm` на render node. Контекст
  GLES 3.2, при неудаче 3.0. Обязательны `GL_EXT_texture_format_BGRA8888`, `eglCreateImageKHR`, `EGL_EXT_image_dma_buf_import(_modifiers)`,
  желательно `EGL_ANDROID_native_fence_sync`.
- Для нас: узел `/dev/dri/renderD128` (226:128) поверх KGSL уже есть, Mesa 27 от lfdevs даёт GBM на kgsl (notes/gpu-plan.md),
  композитор умеет dmabuf. Надо проверить три вещи: (а) feedback отдаёт `main_device` = 226:128 и таблицу форматов;
  (б) `drmGetDeviceFromDevId` находит узел через наш `/sys/dev/char/226:128` (libdrm читает sysfs!); (в) EGL на GBM в Hyprland
  идёт через драйвер kgsl (`MESA_LOADER_DRIVER_OVERRIDE`), не через zink: zink GBM не умеет.
- Чужой опыт: BlackFireAlex/omarchy-android (MIT) жил без `/dev/dri`, поэтому писал патч к aquamarine на 2,5 тыс. строк
  (аллокаторы DMAHeap/SHM/Vulkan для KGSL) и патч к рендеру Hyprland. Сам Hyprland у них вложен в Weston, а тот — в Termux:X11:
  https://github.com/BlackFireAlex/omarchy-android/tree/main/patches . У нас узел есть, поэтому есть шанс обойтись **без патчей**.
- Предлагаю так: Hyprland — одно полноэкранное окно нашего композитора на внешнем мониторе. Дополнительно нужны
  `keyboard-shortcuts-inhibit` (чтобы SUPER доходил), pointer-constraints/relative-pointer, cursor-shape. Тогда все протоколы
  рабочего стола (layer-shell, session-lock, idle-notify, screencopy, foreign-toplevel, IPC Hyprland) Quickshell получает от
  Hyprland, и нам их писать не нужно. Цена: лишний проход композиции на каждый кадр. Другой путь — свой бэкенд aquamarine для
  `AHardwareBuffer`: быстрее, но это вечный форк.

## 4. Панель, меню, темы, агенты

- В 4.x **Waybar, Walker, mako, hypridle, hyprlock убраны** (`bin/omarchy-upgrade-to-quattro`, список retired). Всё делает одна
  программа **omarchy-shell на Quickshell (QML)**: панель, док, меню (Super+Space), уведомления (сама служит
  `org.freedesktop.Notifications`), OSD, буфер обмена, экран блокировки (`WlSessionLock` + PAM), простой (`IdleMonitor`),
  агент polkit, панели сети/Bluetooth/питания. Описание в `docs/omarchy-shell.md`, `manual/46-shell-plugins.md`.
- Откуда оболочка берёт данные: сеть — `Quickshell.Networking` (D-Bus NetworkManager) и `nmcli`; Bluetooth — `Quickshell.Bluetooth` (BlueZ);
  батарея — `Quickshell.Services.UPower` и `powerprofilesctl`; звук — `Quickshell.Services.Pipewire`; ещё MPRIS, SystemTray,
  `Quickshell.Hyprland` (IPC).
- Темы (`docs/theming.md`): `themes/<имя>/colors.toml` → `omarchy-theme-set` генерирует файлы для всех программ из
  `default/themed/*.tpl` в `~/.local/state/omarchy/current/`. Одна команда перекрашивает всё. Свои темы лежат в `~/.config/omarchy/themes/`.
- Агенты (`manual/32-ai.md`): панель агентов (Super+Ctrl+X) показывает лимиты подписок. Общие инструкции лежат в
  `~/.agents/AGENTS.md`, ссылки на них ставятся в `~/.claude/CLAUDE.md`, `~/.codex/AGENTS.md` и др. Скиллы приходят из
  `$OMARCHY_PATH/default/agents/skills/` (omarchy, make-theme, make-plugin, make-app, make-game, contribute, diagnose-crash,
  computer, **phone** — управление Android-телефоном по adb, browser) и ставятся ссылками в `~/.claude/skills`,
  `~/.agents/skills`… База знаний для агентов: `manual/`, `docs/`, а у скилла omarchy есть файлы по темам (hyprland, shell, theming,
  system, apps, hooks, capture).

## 5. Виджеты и язык плагинов

- Виджетов на домашнем экране в нашем смысле у Omarchy нет. Есть **плагины оболочки** на QML (Qt Quick + JavaScript). Каждый плагин —
  git-репозиторий с `manifest.json`, виды: `bar-widget`, `bar`, `panel`, `overlay`, `menu`, `service`. Ставятся через `omarchy plugin add <git-url>`
  в `~/.config/omarchy/plugins/<id>/`, файлы подхватываются при сохранении. Песочницы нет, плагин работает с правами пользователя.
- Каталог https://plugins.omarchy.org (сам каталог MIT: https://github.com/omacom/omarchy-plugin-marketplace). В `registry.json`
  **6019 источников** плагинов. «Почти 7000» из видео — то же порядок, похоже, это они.
- Вывод для OWL: в мире Omarchy общий язык виджетов — QML/JS, не TypeScript. Если отказываться от своего языка, естественный выбор —
  формат плагинов Omarchy. Тогда один и тот же виджет работает и в панели стола, и у нас, но на стороне Android понадобится среда
  QML (Qt for Android, LGPL) либо рисовать виджет в Linux и показывать его поверхностью.

## 6. Лицензии

- Omarchy — MIT (`LICENSE`). Hyprland и aquamarine — BSD-3. Quickshell — LGPL-3.0-only. Qt 6 — LGPL-3/GPL-3. Mesa — MIT.
  greetd — GPL-3 (нам не нужен). Omdroid и omarchy-android — MIT, их патчи и решения можно брать.
- Всё работает отдельными процессами внутри Linux и с нашим приложением не линкуется, поэтому на код лаунчера GPL/LGPL не
  распространяются. Если мы сами раздаём готовый rootfs с бинарниками, обязанности как у дистрибутива: исходники GPL/LGPL по запросу.
  Если ставить пакеты pacman из репозитория Omarchy прямо на телефоне, мы ничего не распространяем.
- Название и логотип «Omarchy» — бренд DHH/Omacom. Свой продукт так не называть, писать «запускает Omarchy».

## 7. Что заработает, что нужно доделать, риски

Без доработок, если подтвердится путь GBM, пункт 3:
- pacman с репозиториями Omarchy (ALARM + `[omarchy]`), Hyprland вложенным окном, omarchy-shell (layer-shell, lock, idle — от Hyprland),
  темы, обои, меню, терминалы, Chromium (у нас с песочницей, у других проектов `--no-sandbox`), CLI агентов, PipeWire/WirePlumber,
  MPRIS. UPower и базовый NetworkManager у нас уже есть (`nmcli general` проверен, notes/linux-machine.md).

Нужны наши заглушки и службы:
- `systemctl --user` (подмножество, см. п. 2), `journalctl`/`systemd-cat`, маркер `/run/systemd/system` только если заглушка честная.
- Запуск сеанса: свой `omarchy-system-session start`, который выполняет `start-hyprland` вместо unit-файла, или unit через нашу заглушку.
- `net.hadess.PowerProfiles` / `org.freedesktop.UPower.PowerProfiles` (+ `powerprofilesctl`).
- NetworkManager: список и подключение Wi-Fi (Android 10+ сам подключать не даёт, только предлагать сеть или открывать панель).
- BlueZ (`org.bluez`) поверх Android: пока нет, панель Bluetooth будет пустой.
- Яркость: виртуальный `/sys/class/backlight` → яркость телефона (у внешнего монитора без DDC/CI её не поменять).
- logind (`org.freedesktop.login1`) уже есть. Проверить Lock/Unlock, PrepareForSleep, Inhibit, на которые смотрят lock и idle оболочки.
- PAM для экрана блокировки (`pam_unix` → setuid `unix_chkpwd`). У Omdroid «idle lock fires and nothing locks».
- Наши службы будут конфликтовать с омарчевскими: уведомления и SystemTray оболочка держит сама. В режиме Omarchy наши выключить
  или пересылать её уведомления в Android. Порталы: `xdg-desktop-portal-hyprland` (захват экрана) + наши (файлы и пр.) через `hyprland-portals.conf`.
- Пакеты, которые ставить нельзя или нужны пустышки: ядро, limine/systemd-boot, plymouth, snapper, mkinitcpio, greetd. Уже есть
  `linux-aarch64-pkgbase-shim` (в репозитории Omarchy).

Главные риски:
1. **GBM/EGL у Hyprland на KGSL.** Без него никак. Если upstream aquamarine не заработает, придётся брать патч BlackFireAlex (2,5 тыс. строк) или писать свой.
2. **Обновления.** `omarchy update` перетрёт нашу Mesa (kgsl) и хуки. Нужен свой репозиторий pacman выше `[omarchy]` с `mesa` на kgsl
   (`provides=mesa`) и пустышками, плюс проверка после транзакции. Omdroid обновления просто запретил. У нас они должны работать,
   и это главное отличие.
3. **Омарчи быстро меняется**: 745 команд, 469 миграций, `systemctl --user` встречается всё чаще. Любая версия может сломать заглушки.
   Нужен автотест «Omarchy стартует», который гоняется после каждого обновления канала stable.
4. **Скорость ptrace-слоя**: оболочка и скрипты постоянно вызывают bash, `hyprctl` (97 скриптов) и читают ФС. BlackFireAlex прямо
   советует «minimize filesystem chatter». Мерить холодный старт и задержку меню.
5. **Память**: Omarchy рассчитана на ноутбук с 16 ГБ. На телефоне вместе Quickshell (~110 МБ и больше), Hyprland, Chromium с prewarm.
6. **Ввод**: SUPER, Alt+Tab, Esc надо забрать у Android до системы (у Omdroid для этого служба специальных возможностей).

## Чужой опыт (смотреть первым)

- **Omdroid** (MIT, 333★, обновлялся 2026-12-18): Arch + Omarchy в Android-приложении через proot. Цепочка X-сервер → cage →
  вложенный Hyprland → omarchy-shell, без systemd, внешний монитор и докинг измерены, обновления системы запрещены:
  https://github.com/zweck/omdroid
- **BlackFireAlex/omarchy-android** (MIT): Termux + proot, патчи aquamarine, Hyprland, Weston и omarchy-shell под KGSL:
  https://github.com/BlackFireAlex/omarchy-android
- **Omamobile** (MIT): мобильная оболочка (панель, лаунчер, жесты) в виде плагинов Omarchy: https://github.com/derekross/omamobile
- Чем мы лучше: свой Wayland-композитор вместо X-цепочки, `/dev/dri/renderD128` и dmabuf, D-Bus-службы, Chromium с песочницей.
  Значит, можно рассчитывать на неизменённые Hyprland и aquamarine и рабочий `omarchy update`.

## Первые шаги

1. Проверить `wayland-info`: dmabuf v4, `main_device`=226:128, таблица форматов. Запустить upstream `Hyprland` из `[omarchy]` окном
   в нашем композиторе и прочитать лог aquamarine (allocator/EGL).
2. Отдельный rootfs: `[omarchy]` stable + `pacman -S omarchy` + `omarchy-provision-user`, пустышки вместо ядра и загрузчика.
3. Запуск через `start-hyprland` + заглушка `systemctl --user`. Записать, что не поднялось, и пройти по п. 7.
