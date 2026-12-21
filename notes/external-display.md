# Внешний монитор на HyperOS 4 (Xiaomi 17 Ultra, Android 17)

Проверено 2026-12-17 по adb, OS4.0.6.0.XPAMIXM, загрузчик закрыт, root нет. Монитор эмулировался через
`overlay_display_devices`, настоящий не подключали.

- `settings put secure mirror_built_in_display 0` — HyperOS сразу возвращает 1, дублирование так не выключить.
- `config_isDesktopModeSupported` = false: десктопный режим Android 17 выключен в прошивке.
- `am start --display N` — Permission Denial.
- `am start` на телефоне, затем `am display move-stack <taskId> N` — работает: приложение на втором экране в 1920×1080,
  своим окном, не копией.
- Полный системный десктоп: модуль HyperDesktopUnlock, нужны root и LSPosed.
- Без root готовое: xdesx (github.com/n2ray/xdesx), окна Android и Ubuntu на мониторе; в xdesk#35 работает на Xiaomi 15 с HyperOS 4.

## Без ADB: что может обычное приложение (2026-12-18)

Тестовая программа с правами обычного приложения (bench/display), настоящий монитор MSI MP165 E6 по USB‑C и эмуляция.

- Монитор виден приложению отдельным экраном 1920×1080 60 Гц в категории presentation, даже пока HyperOS дублирует.
- `Presentation` на мониторе показывается и держится поверх дублирования: свой стол, виджеты, окна Linux можно выводить
  без ADB и root.
- Запуск окна на мониторе (`setLaunchDisplayId`) — Permission Denial и для своей activity, и для чужих.
- Свой приватный виртуальный экран создаётся, но запуск в нём запрещён даже своей activity с `allowEmbedded`
  (в AOSP владельцу разрешено — ограничение HyperOS).
- Доверенный виртуальный экран — нужно `ADD_TRUSTED_DISPLAY`, обычному приложению недоступно.

## Как это делает xdesx

Разбор строк и вызовов в base.apk 1.0.3, код не копируем.

- Сопряжение с отладкой по Wi‑Fi самого телефона (spake2, TLS), ключ хранит у себя; переподключается сам после
  перезагрузки, если отладка по Wi‑Fi включена.
- Запускает `app_process` под uid shell (`xdesx_shell`) и из него зовёт скрытые API: `createVirtualDisplay`,
  `startActivityAsUser` с экраном и `--windowingMode`, `moveRootTaskToDisplay` (запасной путь — `am`), `injectInputEvent`,
  `removeTask`, плотность и политика клавиатуры по экранам, `SurfaceControl`.
- Вывод: виртуальные экраны в своей поверхности на мониторе (`VirtualDisplay.setSurface`, `SurfaceControl` reparent).

Вывод: Android-приложения на монитор — только через shell по собственной отладке по Wi‑Fi (как xdesx, Shizuku).

## Свой процесс с правами shell (2026-12-18, bench/display/shell)

`app_process` под uid 2000 (как `xdesx_shell`), по USB‑ADB; в продукте тот же процесс запускается через собственную отладку по Wi‑Fi.

- Доверенный виртуальный экран 1920×1080 создаётся (флаги PUBLIC|OWN_CONTENT_ONLY|SUPPORTS_TOUCH|TRUSTED|
  OWN_DISPLAY_GROUP|ALWAYS_UNLOCKED|OWN_FOCUS), `am start --display <свой экран>` — ok за ~100 мс: HyperOS запрещает
  только чужие экраны, на свой доверенный пускает.
- Настройки в нём рисуются планшетной раскладкой 1920×1080, телефон при этом не трогается.
- Прокрутка жестом через `injectInputEvent` в этот экран: 52–59 кадров/с при экране на 60 Гц.
- Касание → новый кадр в ImageReader: 40–50 мс (ввод асинхронный, плюс отрисовка и композиция).
- При `release()` с DESTROY_CONTENT_ON_REMOVAL задача приложения закрывается.

## Прототип Oma Desk (2026-12-18, bench/display/desk)

Отдельное приложение dev.omadesk + служба `dev.omadesk.Shell` под uid shell (пока запускается по ADB).

- Связь: служба находит провайдер приложения (`getContentProviderExternal`) и передаёт свой binder; приложение
  отдаёт свой, служба следит за его смертью и закрывает экраны.
- Окно = SurfaceView в Presentation на мониторе; служба создаёт доверенный виртуальный экран прямо на поверхности
  этого SurfaceView и запускает приложение `am start --display`. Пиксели не копируются: YouTube на весь стол —
  служба 0% CPU, стол 5%, YouTube 21%, surfaceflinger 14%.
- Ввод: телефон — трекпад; события стола диспатчатся в Presentation, касания и колесо в окне — `injectInputEvent`
  в его экран. Работают клик, перетаскивание и размер окон, прокрутка, ввод латиницы и Enter.
- Порядок окон: окно наверху получает новый SurfaceView (`VirtualDisplay.setSurface`).
- Док справа, прячется; полный экран как на Mac — без заголовка, строки и дока, строка выезжает у верхнего края.

Открыто: нативная кнопка «на весь экран» внутри приложения. Запрос приложения скрыть системные панели видит только
SystemUI (`onSystemBarAttributesChanged`, `setDisplayWindowInsetsController` — системные права); чистого общего пути
для shell пока не нашли, опрос состояния окон — костыль.

Дополнения прототипа (2026-12-18):
- Прокрутка с трекпада — колесо мыши в то, что под курсором (меню, окно); портретные по манифесту приложения
  открываются вертикальным окном; флаг ROTATES_WITH_CONTENT убран (с ним портретные лежали на боку).
- Полный экран прячет остальные окна, курсор гаснет через 2,5 с без движения.
- AliExpress, уже запущенный на телефоне, держит размеры экрана телефона и в окне обрезан; запущенный с нуля
  ложится ровно при 160/240/320 dpi.
- Вывод звука: служба (shell, MODIFY_AUDIO_ROUTING) ставит предпочтительное устройство для медиа-стратегии
  (`setPreferredDeviceForStrategy`, как xdesx); «Авто» — `removePreferredDeviceForStrategy`. Список — публичный
  `AudioManager.getDevices(OUTPUTS)`.
