# notmyover — Fabric-мод для Minecraft 1.21.1

Мод перехватывает краши Minecraft **до того, как игра закроется**, и не даёт процессу умереть.
Вместо ванильного «Minecraft has crashed!» и `System.exit(-1)` появляется экран, который:

1. объясняет **причину** сбоя и **кто виноват** (мод/файл/класс/строка);
2. предлагает **3 решения**:
   - **1. Выйти из игры** — закрывает игру; если ничего не нажимать, срабатывает автоматически через **60 секунд**;
   - **2. Выйти из мира (не рекомендуется)** — выкидывает в главное меню, процесс игры остаётся жив; возможны баги, т.к. состояние игры уже повреждено;
   - **3. Посмотреть логи** — открывает сохранённый отчёт о краше в блокноте для самостоятельного разбора.
3. сохраняет полный отчёт в `crash-reports/notmyover-<дата>.txt` и пишет причину в `logs/latest.log`.

- id мода: `notmyover`, пакет `com.notmyover.client`, окружение: клиент
- Minecraft 1.21.1, Fabric Loader 0.20.1, Fabric API 0.116.19, Java 21

## Что именно перехватывается

Через миксин в `Minecraft` (1.21.1, маппинги Mojang):

| Точка входа | Когда срабатывает |
|---|---|
| `Minecraft.emergencySaveAndCrash(CrashReport)` | исключение в тике/рендере клиента (`run()` ловит `ReportedException` / `Throwable`) |
| `Minecraft.handleDelayedCrash()` / `delayCrash*` | краш встроенного сервера в одиночной игре (`IntegratedServer.onServerCrash` → `delayCrashRaw`), а также любые отложенные краши |
| `Minecraft.crash(Minecraft, File, CrashReport)` (static) | страховка: любой другой вызов ванильного краша |
| `Minecraft.setScreen(OutOfMemoryScreen)` | `OutOfMemoryError` в главном цикле клиента |

Во всех случаях ванильный `System.exit(-1)` отменяется, вызывается `CrashHandler.handle(...)`.
Повторные исключения, пока экран открыт, молча проглатываются (игра не уходит в бесконечный краш-луп).

**Важно:** мод ловит только Java-исключения (то, что ванилла оформила бы как crash-report).
Нативные падения самой JVM (например, `hs_err`: нехватка памяти на уровне ОС, падение jemalloc/OpenAL/драйвера, `EXCEPTION_ACCESS_VIOLATION`) перехватить из Java нельзя — процесс умирает мгновенно.

## Анализ причины (CrashAnalyzer)

- Разворачивает цепочку исключений до корневой причины (`getCause()`).
- Классифицирует сбой: нехватка памяти (`OutOfMemoryError`), конфликт миксинов, несовместимость версий/нехватка библиотеки (`NoSuchMethodError`, `NoClassDefFoundError`, …), бесконечная рекурсия (`StackOverflowError`), `ConcurrentModificationException`, `NullPointerException` или общая ошибка кода. Для каждой категории — свои подсказки.
- Определяет виновный мод: для каждого кадра стека находит `.class` через загрузчик классов → URL джарки/папки → сопоставляет с `rootPaths` модов из `FabricLoader.getAllMods()`. Служебные пакеты (java, minecraft, lwjgl, mixin/asm, загрузчик) и сам `notmyover` исключаются.
- Показывает: категорию, строку исключения, первый кадр стека («Место»), вероятного виновника (топ-4 мода), подсказки, путь к отчёту.

## Команды для проверки

- `/notmyover test` — через 2 секунды бросает тестовое исключение в клиентском тике, чтобы проверить, что экран перехвата работает (игра не закрывается).
- `/notmyover status` — показывает, перехвачен ли сейчас сбой и сколько осталось до автовыхода.

## Структура проекта

```
D:\Legacy\notmyover\
  build.gradle / gradle.properties / settings.gradle   — как у champbounty (Loom 1.20.2, Gradle 9.9.4, JDK 21)
  src/main/resources/fabric.mod.json                   — environment: client, миксин-конфиг
  src/main/resources/assets/notmyover/icon.png
  src/client/resources/notmyover.client.mixins.json
  src/client/java/com/notmyover/client/
      NotMyOverClient.java    — entrypoint, клиентские команды /notmyover test|status, тик-колбэк
      CrashHandler.java       — перехват, отчёт, таймер 60 с, выход из игры/мира, открытие логов
      CrashAnalyzer.java      — анализ исключения, категория, поиск виновного мода
      CrashDiagnosis.java     — результат анализа
      CrashScreen.java        — экран с причиной и 3 кнопками
      mixin/MinecraftMixin.java — инъекции в точки краша Minecraft
```

## Сборка и установка

```powershell
cd D:\Legacy\notmyover
.\gradlew.bat deployMod     # соберёт build\libs\notmyover-1.0.0.jar и скопирует в D:\Legacy\game\mods
```

Требуется перезапустить игру, чтобы мод загрузился (и чтобы выгрузился удалённый `champbounty`).
