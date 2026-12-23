# Espresso

Editor de transiciones para Windows y Android. La rama principal es `main`. Windows usa WinUI 3 y Android usa la interfaz de ArchiveTune con el mezclador de Espresso.

## Descarga

Descarga el ZIP de Windows x64, selecciona **Extraer todo** y abre `Espresso.exe` desde la carpeta extraída. El paquete está dirigido a Windows 10 x64 (versión 2004 o posterior) y Windows 11 x64. [Releases](https://github.com/ViolettaXeon/espresso/releases)

## Android

El proyecto oficial está en [android-archivetune](android-archivetune/). Abre esa carpeta en Android Studio. El directorio `android/` conserva la implementación anterior como referencia y no se publica. Para generar la variante móvil universal desde `android-archivetune/`, ejecuta `bash gradlew :app:assembleGmsMobileUniversalRelease`. Sin credenciales locales se genera un APK sin firmar.

Para instalar la aplicación, descarga el APK firmado de la misma publicación que el ZIP de Windows. El editor de pantalla completa mantiene las ondas y preajustes. En **Avanzado** puedes equilibrar niveles y ajustar la intensidad, las repeticiones y la realimentación del eco o la duración de la reverberación.

## Publicaciones desde main

Durante los ajustes del mezclador, la [publicación 1.28](https://github.com/ViolettaXeon/espresso/releases/tag/midnightly-159) conserva su etiqueta y el ZIP de Windows. El [APK de Android](https://github.com/ViolettaXeon/espresso/releases/download/midnightly-159/Espresso-midnightly-159-android.apk) se reemplaza en la misma URL. Dentro de la aplicación las versiones avanzan con cada reemplazo (1.29 con código 160, 1.30 con código 161). Si tienes instalada la 1.28, descarga la primera actualización manualmente. Desde la 1.29 el actualizador reconoce la versión en la etiqueta del archivo.

Cada envío a `main` inicia `compile-android` y `compile-windows` por separado. También puedes lanzar `compile-android` o `sign` en `main` para generar y publicar un APK. El flujo `sign` compila ArchiveTune, firma en un trabajo aislado y comprueba certificado, paquete, versión y actividad principal. Antes de cambiar el nombre público comprueba el tamaño y el SHA-256 de la nueva subida. El ZIP de las compilaciones de Windows queda en los artefactos de Actions.

## Compilación

En Windows x64, instala Visual Studio 2022 con la carga de trabajo **Desarrollo de aplicaciones de Windows**, el SDK de Windows y el SDK de .NET 8. Abre `Espresso.sln`, selecciona **x64** como plataforma y ejecuta el proyecto `Espresso.Windows`. También puedes compilarlo con estos comandos desde la raíz del repositorio.

```powershell
dotnet build src/Espresso.Windows/Espresso.Windows.csproj -c Release -p:Platform=x64
dotnet run --project src/Espresso.Windows/Espresso.Windows.csproj -p:Platform=x64
```

La compilación obtiene Windows App SDK y NAudio desde NuGet. Los componentes de Windows App SDK se incluyen junto a la aplicación. Windows controla la disponibilidad del efecto Acrylic según sus ajustes de transparencia.

## Uso

1. En **Playlist**, escribe un nombre y usa **Agregar canciones** para importar archivos locales. Espresso estima el BPM y el pulso de cada pista y prepara una transición entre canciones consecutivas. Usa las flechas para cambiar el orden.
2. Pulsa **Reproducir mezcla** para escuchar la lista en orden con sus transiciones. La mezcla automática sincroniza los BPM cuando son cercanos, incluso cuando uno está expresado al doble. Con **BPM objetivo** puedes sincronizar ambas pistas a un tempo elegido durante el solapamiento. Si dejas el campo vacío, la pista de salida marca el tempo. La sincronización conserva el tono.
3. Pulsa **Personalizar** junto a una canción para editar la transición hacia la siguiente. Puedes cambiar curvas, puntos de entrada y salida, compases, filtros y efectos, y previsualizar con **Escuchar**. El preset **Auto** vuelve a la propuesta de Espresso.
4. Usa **Guardar** para crear un proyecto `.latte` con el orden de la playlist, las rutas y los ajustes de las transiciones. Conserva los archivos de audio en sus ubicaciones. Espresso también abre proyectos anteriores `.empalme` y los guarda en el formato nuevo.

**Editor de dos pistas** permite preparar un mix individual. Arrastra cada forma de onda para ajustar su punto de mezcla. En el espectro, usa la rueda para ampliar y arrastra para recorrer las frecuencias.

Los presets combinan curvas y efectos implementados en Espresso. Los archivos compatibles dependen de los códecs disponibles en Windows. El procesamiento de audio es local.

Para una transición como **Cpr → Macarena**, en **Personalizar** elige **8 compases**, **Superposición**, **Intercambio de graves central** y **Filtro de paso bajo en ingreso**. La curva azul mantiene el volumen de ambas pistas durante la mezcla, la amarilla intercambia los graves a mitad de la transición y la rosa abre el filtro de la pista entrante por separado. Arrastra las ondas para elegir qué fragmentos coinciden y pulsa **Escuchar**.

Elige **Segundos** en el menú de compases para escribir una duración exacta. Los presets incluyen fundidos de cinco segundos y bucles con eco o reverberación. Las formas de onda distinguen graves, medios y agudos, y la línea verde muestra el envío al efecto.

## Código fuente

- `src/Espresso.Windows` contiene la interfaz, los selectores de archivos, el guardado de proyectos y la reproducción.
- `src/Espresso.Audio` contiene el análisis espectral y de tempo, las curvas y el renderizado de la mezcla.

## YouTube Music

Usa la barra **Buscar música** (Ctrl+K) para encontrar canciones, videos, playlists, álbumes y artistas o pegar un enlace. Escucha desde el resultado, agrega canciones a tu mezcla o descarga audio desde su menú. En **Playlist**, **Reproducir mezcla** combina pistas locales y de YouTube con sus transiciones; **Mixear** abre el editor de la transición.

Espresso guarda los enlaces por ID en el proyecto `.latte`. Prepara las pistas a medida que las necesita y conserva copias en `%LOCALAPPDATA%\Espresso\YouTubeCache`. Puedes borrar esa carpeta con Espresso cerrado. Volver a reproducir una pista cuyo audio ya no esté en la caché requiere conexión. Los proyectos existentes con archivos locales conservan su formato.

### Biblioteca privada

Pulsa el icono de cuenta e inicia sesión en YouTube Music mediante WebView2. Consulta la sección **YouTube Music integrado y acceso con Google (0.4.0)** para el guardado de sesión y la sincronización. Este flujo no necesita un JSON OAuth. Las pistas importadas se reproducen mediante el resolvedor anónimo; el audio que requiera autenticación no está disponible en esta versión.

## Descargar de YouTube

En la playlist, pulsa **Descargar de YouTube** y pega el enlace de una canción de YouTube o YouTube Music. Espresso guarda el archivo en **Música → Espresso → Descargas**, analiza el BPM y lo añade a la lista. Los archivos M4A se abren directamente. Si Windows no puede decodificar el audio, el FFmpeg incluido lo convierte a WAV estéreo. La descarga admite respuestas HTTP 200, rangos HTTP 206 y SABR, con un segundo intento mediante otro perfil de resolución.

La descarga funciona con pistas que ofrecen audio directo sin iniciar sesión. Usa la integración no oficial [InnerTubeX](https://github.com/MetrolistGroup/innertubex), por lo que la disponibilidad puede cambiar según la pista y la red. Descarga únicamente contenido que tengas autorización para guardar.

## Actualizaciones automáticas (desde 0.2.9)

Al abrirse, Espresso consulta la última release estable de `ViolettaXeon/espresso`. Descarga el ZIP x64, verifica su tamaño y SHA-256 contra los metadatos de GitHub y espera a que no haya reproducción, operaciones en curso ni cambios sin guardar. Entonces cierra la ventana, reemplaza los archivos del paquete y vuelve a abrirse. Esta primera versión debe descargarse y extraerse manualmente.

El actualizador independiente espera a que termine Espresso y usa `Espresso-files.txt` para reemplazar y retirar solo archivos de la distribución. Conserva proyectos `.latte`, música, descargas y ajustes. Guarda copias de respaldo e intenta restaurarlas si falla la instalación. Requiere una carpeta con permiso de escritura; no solicita elevación. Una instalación fallida no se reintenta automáticamente para la misma versión. Los registros y respaldos permanecen en `%LOCALAPPDATA%/Espresso/Updates`, y los errores de consulta en `%LOCALAPPDATA%/Espresso/update.log`. Si no hay red, la aplicación sigue funcionando. No es una instalación transaccional resistente a cortes de energía.

La adaptación de audio toma como referencia el transporte por rangos/SABR y la decodificación de [Metrolist Desktop 14.0.1](https://github.com/MetrolistGroup/Metrolist/tree/v14.0.1). No incluye su navegador para tokens PO ni garantiza acceso a canciones restringidas por YouTube.

## Interfaz de escritorio (0.3.0)

La organización visual toma como referencia Metrolist Desktop 14.0.1 y se adapta a WinUI 3 con Acrylic: navegación lateral adaptable, inicio con accesos a música y proyectos, biblioteca con miniaturas de YouTube y reproductor persistente con pausa, detención y volumen de salida. La barra de acciones de la biblioteca usa el desbordamiento nativo de CommandBar para ventanas estrechas. Los archivos locales muestran un icono musical cuando no hay portada.

El botón Mixear de cada pista abre la transición hacia la siguiente. Cambiar entre Inicio y Biblioteca conserva la reproducción. Desde 0.4.0 el buscador vive dentro de la ventana. No se incluyen recomendaciones personalizadas ni todas las funciones de Metrolist.

## Buscar por categoría (0.3.2)

Buscar música permite filtrar por Canciones, Videos, Playlists, Álbumes y Artistas con filtros del catálogo de YouTube Music. Recuerda el texto y la categoría durante la sesión. Canciones y videos admiten selección múltiple; los videos se usan como audio. Al abrir un artista se muestran las canciones y álbumes que devuelve su página pública; desde un álbum se pueden elegir pistas o agregarlo completo. No se garantiza la discografía completa del artista. También admite enlaces `/channel/UC…` y `/browse/UC…`.

## YouTube Music integrado y acceso con Google (0.4.0)

La búsqueda ahora está dentro de la ventana, con acceso por Ctrl+K, filtros por tipo y acciones de escuchar, agregar a la mezcla y descargar. Inicio muestra tarjetas de las playlists sincronizadas; los filtros de ambiente consultan playlists públicas. Descargado y En caché muestran el audio que Espresso ha guardado en el equipo.

El botón de cuenta abre Google/YouTube Music en Microsoft Edge WebView2. Después de iniciar sesión y elegir la cuenta dentro de YouTube Music, pulsa Usar esta cuenta. Espresso consulta la biblioteca autenticada con InnerTubeX, comprueba la sesión y guarda sus datos con DPAPI para el usuario actual de Windows. Los datos de sesión se transfieren al auxiliar por entrada estándar, nunca por argumentos de proceso ni archivos de texto. Cerrar sesión borra el archivo cifrado, la copia de la biblioteca y los datos del perfil WebView2.

No necesitas un proyecto OAuth para este flujo. Se requiere WebView2 Runtime. Google puede rechazar el navegador integrado; no se modifica el agente de usuario ni se oculta WebView2. El acceso real y las cuentas de marca requieren verificación en el equipo del usuario. La sincronización es de YouTube Music hacia Espresso: actualiza las listas al pulsar Sincronizar y consulta su contenido al abrirlas. No modifica playlists remotas ni sobrescribe tus mezclas locales. El acceso anónimo a búsqueda y descargas permanece disponible.

Las descargas utilizan InnerTubeX 0.13.2, rangos/SABR y FFmpeg, ya incluidos en el paquete. La sesión de Google se usa para la biblioteca, no para sortear restricciones de reproducción. El menú Buscar actualizaciones comprueba GitHub; el paquete actualiza también el descargador y FFmpeg.

Esta adaptación incluye el inicio, búsqueda, biblioteca, cuenta, descargas y mezclador. Together, recomendaciones personalizadas y las estadísticas completas de Metrolist no forman parte de esta versión.
