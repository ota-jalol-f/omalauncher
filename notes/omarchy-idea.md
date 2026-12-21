# Omarchy на телефоне — идея (2026-12-21)

Мысль пользователя: лаунчер не строит свой рабочий стол, а запускает внутри настоящий Omarchy (Arch + Hyprland),
неизменённый, и обновляется вместе с ним. Наша часть — прослойка, которая для Omarchy выглядит как обычный
ARM-компьютер: видеокарта, звук, камеры, декодер, сеть, Bluetooth, батарея, питание через стандартные интерфейсы
Linux. Телефонный лаунчер выглядит как Omarchy (общие темы), агенты настраиваются так же, как в Omarchy.

## Как могло бы работать
- Hyprland окном на весь монитор внутри нашего композитора (вложенный режим aquamarine).
- Android-приложения внутри Hyprland — окна Linux через мост: кадры виртуальных дисплеев Android без копий, ввод обратно.
- NetworkManager/iwd, BlueZ, UPower, logind, яркость — наши D-Bus-службы поверх Android.
- Виджеты стола — Quickshell (QML/JS) самого Omarchy. Виджеты телефона (OWL) — решать позже, возможно один язык.

## Риски и неизвестное
- systemd: uwsm и пользовательские службы; настоящий PID 1 без root невозможен.
- aarch64-пакеты самого Omarchy.
- Чего Android не даёт приложению (управление Wi-Fi и т. п.).
- Скорость движка на множестве процессов.

## Следующий шаг
Эксперимент: Hyprland с конфигами Omarchy окном на мониторе; посмотреть, что работает. Исследование —
notes/omarchy-research.md.

## Замеры 2026-12-21
Скорость Burrow, одна статическая программа (Android напрямую → Linux под Burrow):
getppid 333 → 268 нс; stat 1,0 → 3,3 мкс; open+close 1,6 → 3,8 мкс; mmap, pipe, fork — одинаково;
fork+exec 1,47 → 1,76 мс. Перехватываются только вызовы с путями (~2 мкс), остальное на скорости железа.
Свой движок с нуля не нужен; если понадобится — ускорять пути (кэш).

systemd 262 `--user` под Burrow: после создания /run/systemd/system проходит проверку sd_booted и встаёт на
«Failed to pin cgroup hierarchy / Failed to allocate manager object»: нет /sys/fs/cgroup, а /proc/self/cgroup
показывает группы Android (/apps/uid_10567/...). Путь без костылей: Burrow даёт программам cgroup v2 —
делегированное поддерево /sys/fs/cgroup/user.slice/... (mkdir, cgroup.procs, cgroup.events, subtree_control),
и /proc/<pid>/cgroup по своему учёту процессов. Тогда работает настоящий systemd --user, а не подделка.

## Hyprland на нашем слое (2026-12-21) — работает
Hyprland 0.57.2 из Arch Linux ARM запущен окном на мониторе, рисует видеокартой (EGL/GLES через GBM на KGSL),
внутри живой foot. Что понадобилось (всё по официальному коду, не догадки):
1. Burrow: наш render node отвечает на DRM как настоящий (patches/burrow/0005): AUTH_MAGIC и прочие без
   DRM_RENDER_ALLOW → EACCES (drm_ioctl_permit), GET_CAP: PRIME=импорт|экспорт, TIMESTAMP_MONOTONIC=1, syncobj=0.
   Иначе libdrm drmIsMaster() считает узел главным и aquamarine просит lease.
2. Mesa: аппаратные буферы берутся у лаунчера по OMA_HARDWARE_BUFFERS, а не у ближайшего композитора
   (иначе вложенный композитор ждёт сам себя).
3. Формат кадра: aquamarine CWaylandOutput::test() — заглушка `return true; // TODO`, поэтому Hyprland не
   переходит на XBGR8888 и требует XRGB8888. Объявлять BGRA всем нельзя: программы берут ARGB первым и теряют
   UBWC (Firefox ушёл на format 5 linear). Правильно: доделать test() в aquamarine (сверять формат с таблицей
   dmabuf хозяина) — отдать авторам; до тех пор — пакет aquamarine в нашем репозитории.
Проверено с временным объявлением BGRA: foot в Hyprland на мониторе.
Дальше: оболочка Omarchy (Quickshell) и systemd --user через cgroup v2 в Burrow.
