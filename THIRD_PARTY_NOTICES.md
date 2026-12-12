# Компоненты и источники

Собственный код приложения доступен под [GPL-3.0-only](LICENSE). Версии прямых зависимостей приведены в [app/build.gradle.kts](app/build.gradle.kts) и [gradle/libs.versions.toml](gradle/libs.versions.toml). Исходники соответствующего выпуска находятся в теге с номером версии APK.

## Программные компоненты

- [TeamNewPipe / NewPipeExtractor v0.27.1](https://github.com/TeamNewPipe/NewPipeExtractor/tree/v0.27.1) — [GNU GPL версии 3 или более поздней](https://github.com/TeamNewPipe/NewPipeExtractor#license). Приложение использует библиотеку через Gradle. Для совместимости с Android 8–12 с 12 декабря 2026 года в [сценарии сборки](app/build.gradle.kts) изменён байткод класса `org.schabi.newpipe.extractor.utils.Utils`. Методы `URLEncoder.encode` и `URLDecoder.decode` получают имя кодировки вместо объекта Charset. [Исходный архив этой версии](https://github.com/TeamNewPipe/NewPipeExtractor/archive/refs/tags/v0.27.1.zip).
- [AndroidX](https://android.googlesource.com/platform/frameworks/support/), [Media3 1.10.1](https://github.com/androidx/media/tree/1.10.1), [Kotlin](https://github.com/JetBrains/kotlin), [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines), [Gradle Wrapper](https://github.com/gradle/gradle/tree/v8.13.0) и [Android desugared libraries](https://github.com/google/desugar_jdk_libs) — [Apache License 2.0](licenses/Apache-2.0.txt). В APK сохранены доступные уведомления библиотек.
- [YouTube.js 18.3.0](https://www.npmjs.com/package/youtubei.js/v/18.3.0) — [MIT](licenses/youtubei.txt). Модуль авторизации и его зависимости собираются с помощью [esbuild](https://github.com/evanw/esbuild) из [зафиксированных версий](auth/package-lock.json). Вход использует [телевизионный протокол](https://ytjs.dev/guide/authentication). Адаптер ограничивает доступ к сети и запрашиваемые разрешения.
- [quickjs-kt 1.0.2](https://github.com/dokar3/quickjs-kt/tree/v1.0.2) — [Apache License 2.0](licenses/Apache-2.0.txt). Включает [QuickJS](https://github.com/bellard/quickjs/tree/f1139494d18a2053630c5ed3384a42bb70db3c53) под [MIT](licenses/quickjs.txt) и [c-vector](https://github.com/eteran/c-vector/tree/774773d4cb1e66dd736e90e7f482d4f22af464c6) под [MIT](licenses/c-vector.txt).
- [ZXing Core 3.5.3](https://github.com/zxing/zxing/tree/zxing-3.5.3/core) — Copyright ZXing authors, [Apache License 2.0](licenses/Apache-2.0.txt). QR-коды создаются на телевизоре.
- [nanojson](https://github.com/TeamNewPipe/nanojson/tree/e9d656ddb49a412a5a0a5d5ef20ca7ef09549996) — Copyright 2011 The nanojson Authors, [Apache License 2.0](licenses/Apache-2.0.txt).
- [jsoup 1.24.1](https://github.com/jhy/jsoup/tree/jsoup-1.24.1) — [MIT](licenses/jsoup.txt).
- [Protocol Buffers Java Lite 4.36.2](https://github.com/protocolbuffers/protobuf/tree/v36.2) — [BSD](licenses/protobuf.txt).
- [Rhino и Rhino Engine 1.8.1](https://github.com/mozilla/rhino) — [Mozilla Public License 2.0](licenses/MPL-2.0.txt). Исходный код из Maven Central — [rhino](https://repo.maven.apache.org/maven2/org/mozilla/rhino/1.8.1/rhino-1.8.1-sources.jar) и [rhino-engine](https://repo.maven.apache.org/maven2/org/mozilla/rhino-engine/1.8.1/rhino-engine-1.8.1-sources.jar).
- Для модульных тестов используются [JUnit 4](https://github.com/junit-team/junit4) и [JSON-java](https://github.com/stleary/JSON-java).

## Данные

Справочник каналов составлен из [структурированных данных Wikidata](https://www.wikidata.org/wiki/Wikidata:Licensing) под CC0. Для обновления справочника доступен [скрипт PowerShell 7](scripts/make-directory.ps1) с параметром `-Refresh`. Данные меняются со временем. Для обычной сборки обновление не требуется.

Метки интеграций предоставляют участники [SponsorBlock](https://sponsor.ajay.app/). [Условия использования базы и API](https://github.com/ajayyy/SponsorBlock/wiki/Database-and-API-License) — [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/). Приложение получает только интервалы категории `sponsor` с действием `skip`, проверяет длительность и объединяет пересечения при просмотре. База меток не включена в поставку.

Права на материалы каналов, изображения, комментарии и товарные знаки принадлежат их владельцам. Проект не является официальным приложением YouTube.
