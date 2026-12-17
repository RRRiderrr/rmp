# Компоненты и атрибуция

Перечень относится к контрольной сборке 0.1.2. Версии основных зависимостей зафиксированы в app/build.gradle. Для проверки транзитивных версий используется ./gradlew :app:dependencies --configuration releaseRuntimeClasspath.

| Компонент | Версия | Лицензия или источник |
|---|---|---|
| Kotlin и Coroutines | 2.1.21, 1.10.2 | [Apache 2.0](licenses/Apache-2.0.txt) |
| AndroidX Activity, RecyclerView, Lifecycle | 1.10.1, 1.4.0, 2.8.7 | Apache 2.0 |
| [AndroidX Media3](https://github.com/androidx/media) | 1.6.1 | Apache 2.0 |
| [OkHttp и okhttp-tls](https://github.com/square/okhttp) | 4.12.0 | Apache 2.0 |
| [Coil](https://github.com/coil-kt/coil) | 2.7.0 | Apache 2.0 |
| [libtorrent4j](https://github.com/aldenml/libtorrent4j) | 2.1.0-39 | [MIT и уведомления](licenses/libtorrent4j.txt). Готовые JNI-библиотеки для трёх ABI |
| [libtorrent](https://github.com/arvidn/libtorrent) | В составе libtorrent4j | [BSD и сопутствующие уведомления](licenses/libtorrent.txt) |
| Gradle Wrapper | 8.11.1 | Apache 2.0. Только сборка |
| JUnit, AndroidX Test, MockWebServer, kXML2, JSON-java | Тестовые области Gradle | Не входят в распространяемую сборку |

Корневой сертификат ISRG Root X1 является открытым сертификатом центра сертификации из [официального набора](https://letsencrypt.org/certificates/). В нём нет закрытого ключа.

Титры открытых фильмов Blender Foundation сохранены. Ссылки на исходные работы и раздачи предоставляет [WebTorrent](https://webtorrent.io/free-torrents). Пример атрибуции — [Big Buck Bunny](https://peach.blender.org/about/). Ресурсы транслируются с серверов источников. [TVmaze](https://www.tvmaze.com/api) указывает CC BY-SA для использования API. Отдельные условия правообладателей изображений и провайдеров сохраняются. This product uses the TMDB API but is not endorsed or certified by TMDB. До публичного распространения необходимы полная проверка атрибуции TMDb, условий публичных трансляций, транзитивных уведомлений JNI, архивов исходников и отображение требуемых лицензий в приложении.

Из проекта RMP использованы его значок и пара изображений VPN. Сторонние APK, их ресурсы и реализации не включены.
