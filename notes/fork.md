# Форк: устройство и сборка

Телефон: Xiaomi 17 Ultra. Главное требование: лаунчер остаётся быстрым и лёгким,
поэтому правки не должны ухудшать производительность.

## Ветки
- `main` — зеркало `upstream/main` (SimonSchubert/omalauncher), своих коммитов в нём нет.
- `avalv` — наши правки поверх main. Свежий upstream подтягиваем так: `git fetch upstream`,
  затем `git checkout main && git merge --ff-only upstream/main`, затем `git checkout avalv && git rebase main`.
- Автор обычно сам переписывает идеи чужих PR. Когда он выпускает то, что мы уже взяли себе,
  наш вариант выбрасываем при rebase и остаёмся на его версии.

## Своё приложение рядом с оригиналом
- `applicationIdSuffix = ".avalv"` → пакет `dev.omalauncher.avalv`, имя «Omalauncher A»
  (`app/src/foss/res/values*/strings_fork.xml`). Ставится рядом с версией из Play, не трогая её.
- Собираем flavor `foss` (больше возможностей, без закрытой библиотеки Play).
- Ключ подписи: `signing/` (release.jks + keystore.properties), на него ссылается симлинк
  `keystore.properties` в корне. Всё это вне git (.gitignore). Ключ нужно бэкапить: без него
  обновить приложение не получится, только переустановить с потерей данных.
  Осторожно: `git clean -x` удалит `signing/` и `dist/`.

## Сборка на сервере (avalv_srv)
- JDK 17 и 25 (apt), Android SDK `~/Android/Sdk` (platform 37.0, build-tools 37, NDK 30.0.16248370, cmake 3.22.1).
- Один раз на checkout, и снова, если сборка попросит:
  `./scripts/fetch-proot.sh`, `./scripts/fetch-ghostty-vt.sh`,
  `JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./scripts/fetch-sherpa.sh`
- APK: `JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64 ./gradlew :app:assembleFossRelease`
  → `app/build/outputs/apk/foss/release/`, готовые сборки копируем в `dist/` (вне git).

## Релизы
- `fork/release.sh <N> ["что нового"]` из ветки `avalv` (рабочее дерево чистое): собирает подписанный
  foss APK здесь, на сервере (быстро), кладёт его и `.sha256` в `dist/` и создаёт GitHub-релиз с тегом
  `<версия автора>-avalv.<N>`. Это основной способ — решено собирать на сервере, Actions медленнее.
- `fork/release.sh --ci <N> ["…"]`: только поставить тег, а собрать в GitHub Actions
  (`.github/workflows/fork-release.yml`) — запасной вариант, если сервер недоступен. На релиз, выпущенный
  с сервера, Actions тоже запускается, видит готовый релиз и за ~20 с завершается без сборки.
- Для Actions нужны секреты репозитория KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD —
  ключ из `signing/`. Форк публичный, минуты Actions для публичных репозиториев бесплатны.
- N начинается с 1 для каждой версии автора: 1.15.0-avalv.1, .2, …; после 1.16.0 снова .1.
- versionCode = код автора × 100 + N (`-PforkBuild`, конец `app/build.gradle.kts`).
- Теги не начинаются с `v`, чтобы не запускать release.yml автора.
- Лаунчер обновляется сам: настройки → обновления → «обновить» скачивает APK с релизов форка
  (`BuildConfig.UPDATE_REPO`), сверяет SHA-256 и открывает его в стандартном установщике (ACTION_VIEW через
  FileProvider, `cache/update/`). Первый раз Android попросит разрешить установку из лаунчера.
  PackageInstaller-сессии не используем: на HyperOS после проверки Play Защиты установка молча не шла.
- Скачать вручную: https://github.com/avalv/omalauncher/releases

## Автоподтягивание изменений автора
- `fork/sync.sh` по cron на этом сервере, каждый день в 05:37 МСК (`crontab -l`), лог — `logs/sync.log`.
- Если у автора вышел новый релиз `vX.Y.Z`: обновляет `main`, вливает тег в `avalv`, при изменении
  скриптов сборки пересобирает proot/ghostty/sherpa, гоняет тесты и сборку. Всё чисто — пушит и
  выпускает `X.Y.Z-avalv.1` (собирает Actions), телефон увидит обновление.
- Конфликт или упавшие тесты — ничего не выпускает (слияние откатывается) и открывает issue в форке:
  GitHub пришлёт уведомление, разбираем вручную.
- Пропускает запуск, если checkout не на `avalv` или есть незакоммиченные изменения (идёт работа).
- Не через GitHub Actions: встроенный токен Actions не может пушить изменения workflow-файлов автора,
  а класть в секреты личный токен с правами `workflow` не хотим.

## Два движка Linux: proot и Burrow
- Переключатель: настройки → linux → «движок Linux». По умолчанию proot. Смена перезапускает Linux, файлы общие.
- Burrow (GPL-3.0) собирает `scripts/fetch-burrow.sh` из закреплённого коммита форка avalv/burrow (форк n2ray/burrow,
  это версия из xdesx) с патчами `patches/burrow`. Оригинал: RickyTr99/burrow, история у них разная, сливать через git нельзя.
- Обновить: подтянуть n2ray в avalv/burrow, поменять `BURROW=` в скрипте, пересобрать, `fork/check.sh`, на телефоне
  `bench/engines/live.py` и `bench/assistant/direct.py`, сравнить с `bench/engines/results.md`.
- Формат имитации жёстких ссылок у движков один (`.l2s`). Перед Burrow `LinkChains` убирает старые цепочки, лежащие рядом
  с файлами, а `/.l2s` создаётся заранее: корень Arch закрыт на запись, и Burrow иначе складывает их рядом.
- Burrow нужны канонические пути (`/data/data/…`, не `/data/user/0/…`), иначе относительные пути в подключённых папках не работают.
- При каждом старте движок проверяется пробной командой; не прошёл — лончер сам возвращается на proot.

## Правило: всё проекта лежит в проекте
Сборки, ключи, тестовые файлы и заметки хранятся только в папке проекта (лишнее — в .gitignore).
Вне проекта допустимы только общие инструменты: JDK, `~/Android/Sdk`, кэши `~/.gradle` и `~/.cache/zig`.

## Потом
- Автосборка в GitHub Actions форка и автообновление на телефоне. foss-сборка ищет обновления
  в GitHub Releases автора, это надо перенаправить на наш форк.

## Где лежит код форка (2026-12-09)
Чтобы слияния с автором не конфликтовали, наше живёт в своих файлах, а в файлах автора — только короткие вызовы:
- строки интерфейса форка — `res/values*/strings_avalv.xml` (новые: `scripts/add-string.py avalv <key> ...`);
  свои области (hearing, prompts, translation) — в своих файлах; в строках автора ничего не меняем;
- функции языка форка — `owl/.../lang/Fork.kt`.
