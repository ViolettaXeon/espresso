# Descargador de YouTube para Espresso

Este ejecutable auxiliar independiente usa [InnerTubeX v0.13.2](https://github.com/MetrolistGroup/innertubex/tree/v0.13.2), el mismo proyecto de resolución de streams que usa [BitChord](https://github.com/kushagrasinghx/BitChord). Usa acceso anónimo y procesa un video por llamada.

El código fuente del descargador está en [el repositorio de Espresso](https://github.com/ViolettaXeon/espresso/tree/main/tools/YouTubeDownloader). La licencia de este componente y de InnerTubeX es GPL-3.0. La licencia y el código fuente de InnerTubeX están en el enlace a la versión indicada. Maven descarga las dependencias declaradas en `pom.xml`.

Compila con JDK 21 y `mvn -B -f tools/YouTubeDownloader/pom.xml package`. El JAR y sus dependencias se publican junto con Espresso. Para probar el binario, ejecuta `espresso.youtube.DownloadKt --version` con el JAR y `lib/*` en el classpath. Para descargar recibe un ID de video y una carpeta de destino existente, y devuelve metadatos en JSON cuando termina. Usa archivos temporales y entrega audio directo M4A o WebM.

El paquete Windows incluye FFmpeg 8.1.2 del artefacto JavaCPP 1.5.14 de Maven Central, con SHA-256 fijado en el workflow. FFmpeg se ejecuta como proceso independiente y las DLL se distribuyen sin modificaciones. Fuentes y configuración de compilación: https://github.com/FFmpeg/FFmpeg/tree/n8.1.2 y https://github.com/bytedeco/javacpp-presets/tree/1.5.14/ffmpeg. El paquete incluye las licencias LGPL 2.1 y Apache 2.0 de estos componentes. Se puede sustituir FFmpeg por una compilación compatible manteniendo sus DLL. El workflow comprueba la conversión real de Opus/WebM a PCM WAV.

Las operaciones `--library` y `--private-browse` reciben un objeto de sesión de YouTube Music por stdin (máximo 64 KiB). Verifican la cuenta con `accountMenu` antes de leer la biblioteca con InnerTubeX. La sesión no se imprime y solo se usa para estas consultas autenticadas. La aplicación guarda ese objeto con DPAPI; no debe pasarse como argumento de línea de comandos.
