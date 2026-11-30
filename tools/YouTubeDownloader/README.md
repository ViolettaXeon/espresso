# Descargador de YouTube para Espresso

Este ejecutable auxiliar independiente usa [InnerTubeX v0.13.2](https://github.com/MetrolistGroup/innertubex/tree/v0.13.2), el mismo proyecto de resolución de streams que usa [BitChord](https://github.com/kushagrasinghx/BitChord). Usa acceso anónimo y procesa un video por llamada.

El código fuente del descargador está en [el repositorio de Espresso](https://github.com/ViolettaXeon/espresso/tree/main/tools/YouTubeDownloader). La licencia de este componente y de InnerTubeX es GPL-3.0. La licencia y el código fuente de InnerTubeX están en el enlace a la versión indicada. Maven descarga las dependencias declaradas en `pom.xml`.

Compila con JDK 21 y `mvn -B -f tools/YouTubeDownloader/pom.xml package`. El JAR y sus dependencias se publican junto con Espresso. Para probar el binario, ejecuta `espresso.youtube.DownloadKt --version` con el JAR y `lib/*` en el classpath. Para descargar recibe un ID de video y una carpeta de destino existente, y devuelve metadatos en JSON cuando termina. Usa archivos temporales y entrega audio directo M4A o WebM.
