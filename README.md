# Duplika

Clonador y editor de APK para Android (minSdk 29, target 37). Todo se procesa en el propio móvil, sin conexión: la app no pide permiso de internet.

## Estructura

- `engine/`: Kotlin/JVM puro, sin dependencias de Android. Se puede probar en el ordenador.
  - `dex/`: lector y reescritor DEX propio. Cambia cadenas y extrae clases reasignando índices sobre la marcha, sin cargar el DEX como objetos.
  - `zip/`: lector/escritor ZIP con copia sin recomprimir y alineación de 4 B / 16 KB.
  - `ApkProject`: proyecto con los APK originales intactos y los cambios guardados aparte.
  - `RenamePlan`, `ManifestTransform`, `CloneBuilder`: cambio de identificador, proveedores, permisos y firma.
  - `CodeTool`: Java (JADX) y smali (ARSCLib). Las clases editadas van en un DEX nuevo que se carga el primero.
    - `SourceExporter`: vuelca la app descompilada a un ZIP (Java, smali, manifiesto y recursos).
  - `ResourceTool`, `ManifestEditor`, `Analyzer`.
- `app/`: interfaz en Jetpack Compose.

## Compilar

Necesita JDK 21 y el SDK de Android (plataforma 37.2) indicado en `local.properties` (`sdk.dir=...`).

    ./gradlew :app:assembleRelease

`signing/` contiene la clave con la que se firma Duplika. Consérvala: sin ella no se pueden publicar actualizaciones sobre la versión instalada. No la subas a un repositorio público.

Las pruebas usan APK reales: `DUPLIKA_APKS=/carpeta/con/apks ./gradlew :engine:test` (esperan `newpipe.apk` y `termux.apk`).

## Componentes de terceros

JADX 1.5.6, ARSCLib 1.4.0, apksig, Jetpack Compose, Kotlin y Gson: Apache 2.0. SLF4J: MIT.
