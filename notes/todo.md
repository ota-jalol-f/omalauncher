# Список дел

Главное правило (2026-12-20): никаких костылей, железо телефона используется полностью, производительность и оптимизация
важнее простоты разработки. Сначала идеальное решение, потом вопрос, как его поддерживать.

## Сейчас

- [x] Кадр без последней копии, со сжатием UBWC: Vulkan, OpenGL и Chromium (через GBM). 2026-12-20, сборка .19.
- [x] Своя сборка Mesa 26.3.2 (`scripts/mesa/native`), внутри APK. Обновление: сменить `MESA=` в build.sh, наложить патч,
      собрать, новый SHA256 в `NativeMesa.kt`, проверить на телефоне.
- [ ] Видео через декодер телефона, YouTube в Linux-браузере. Основа: Re-s/droidspaces-media-decode (Apache 2.0), VA-API
      драйвер под Qualcomm с разбором H.264/HEVC/VP9/AV1. Менять надо `dmd_session_*` (у них /dev/video32, приложению он
      закрыт) на свой канал к MediaCodec в лаунчере. Мост lfdevs (termux-va) под GPL-3, не брать. Chromium раздаёт буферы
      до декодирования (doc/browser-vaapi-guide.md), поэтому одна копия кадра нужна; делать её на видеокарте.
- [x] Claude Desktop на новом пути видеокарты: работает, вход не проверялся.
- [x] Claude Desktop стоит в рабочем Linux пользователя (AUR, makepkg напрямую: yay ошибочно требует edk2-ovmf), `--no-sandbox` в
      `~/.config/claude-desktop-flags.conf`. Вход через Google сайт Claude на Android-браузере запрещает сам («can't be finished on this device»),
      предлагает вход по почте того же аккаунта.
- [x] Лаунчер — браузер Linux по умолчанию (`omalauncher-browser.desktop`, `/etc/xdg/mimeapps.list`). Программа, у которой есть
      свои ссылки (`x-scheme-handler/…`), открывает страницы в Auth Tab, и её ссылки возвращаются к ней (`LinkSource.kt`,
      `AuthTabActivity.kt`). Программа узнаётся по процессу, который вызвал `xdg-open`.
- [x] Панель клавиш стола над клавиатурой телефона (`desk-keybar.owl`, `DeskKeys.kt`): Linux, терминал, Android, сочетания стола.
- [x] Клавиатура телефона в Android-окнах стола, любой язык. У окна программы свой фокус (OWN_FOCUS, не снимать: без него Chrome
      забывает поле), тачпад в окне без фокуса, системные клавиши ловит окно в 1 точку (`FocusShare.kt`), «Назад» сразу после
      закрытия клавиатуры не считается, кнопка «Клавиатура» шлёт программе OK (DPAD_CENTER). Образцы: HPotty36/ShizukuTrackpad
      (без лицензии, только подход), Smart-Home-User/PortalPad (MIT).
- [ ] Железная клавиатура: когда впереди Android-окно, клавиши идут сразу в него, сочетания стола (Alt+Tab) не срабатывают.
- [x] Тень и граница окон, зелёная кнопка как в macOS, скорость курсора слайдером, поиск в меню по щелчку, группы Linux и Android.
- [ ] Хранилище паролей Linux: gnome-keyring, ключ создаёт лаунчер и держит в Android Keystore, отпирает при старте шины через
      `gnome-keyring-daemon --unlock`. Electron и Chromium берут его только на узнанном столе (XDG_CURRENT_DESKTOP) или с
      `--password-store=gnome-libsecret`.
- [ ] Тёмная тема Android для Linux-программ: `xdg-desktop-portal-gtk` и ключ `color-scheme`, чтобы портал отдавал
      org.freedesktop.appearance; GTK уже настраивает `GuestThemeConfig.kt`. Менять на ходу вместе с Android.
- [ ] Снимки экрана на столе: весь экран, окно, область; миниатюра после снимка, поделиться, копировать; раздел в настройках.
- [ ] Telegram Desktop из репозитория (7.4.1, 56 МБ), вход по QR с телефона.
- [ ] WebGPU. Выяснено: software_rendering_list.json, запись 186 (crbug 442791440, 475935650) пускает WebGPU рядом с OpenGL
      на Linux только Intel 12+ и NVIDIA; остальные не проверены, это не вендор-лок. Даже без запрета Dawn отказывает: у Turnip
      на KGSL, похоже, нет семафоров OPAQUE_FD (есть только SYNC_FD). Нужна доработка драйвера.

## Потом

- [ ] Mali: сделать тот же путь (узел `/dev/dri` в Burrow, dma-buf из PanVK, приём в драйвере Android). Проверить на
      настоящем телефоне с Mali: купить, взять у знакомых или удалённый (Google Android Device Streaming, AWS Device Farm).
      Посмотреть ZenFox3/Mali_Termux-WSI: похожий путь без копий на Mali.
- [ ] Бэкапы Linux и данных лаунчера (виджеты, настройки, дом Linux): сделать, восстановить, проверить восстановление.
- [ ] Xwayland, Wine, FEX, Steam ARM64 (`notes/gpu-plan.md`).
- [ ] Debian 13 рядом с Arch, только если упрёмся в пакеты (`notes/linux-distro.md`).
- [ ] Уборка после стола: эмулятор, образы, старые APK в `dist/`.

Две рамки у Chromium (наша и его собственная) оставляем как есть: решение пользователя.
