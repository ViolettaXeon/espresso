# Empalme

Editor de transiciones para Windows escrito en C# y XAML con WinUI 3. Usa Desktop Acrylic como fondo de la ventana y los controles de Windows para elegir archivos y ajustar la mezcla.

## Descarga

Descarga el ZIP de Windows x64 de [Releases](https://github.com/ViolettaXeon/empalme/releases), selecciona **Extraer todo** y abre `Empalme.Windows.exe` desde la carpeta extraída. El paquete está dirigido a Windows 10 x64 (versión 2004 o posterior) y Windows 11 x64.

## Compilación

En Windows x64, instala Visual Studio 2022 con la carga de trabajo **Desarrollo de aplicaciones de Windows**, el SDK de Windows y el SDK de .NET 8. Abre `Empalme.sln`, selecciona **x64** como plataforma y ejecuta el proyecto `Empalme.Windows`. También puedes compilarlo con estos comandos desde la raíz del repositorio.

```powershell
dotnet build src/Empalme.Windows/Empalme.Windows.csproj -c Release -p:Platform=x64
dotnet run --project src/Empalme.Windows/Empalme.Windows.csproj -p:Platform=x64
```

La compilación obtiene Windows App SDK y NAudio desde NuGet. Los componentes de Windows App SDK se incluyen junto a la aplicación. Windows controla la disponibilidad del efecto Acrylic según sus ajustes de transparencia.

## Uso

1. Carga las pistas A y B. Empalme decodifica los archivos con Media Foundation y analiza localmente hasta los primeros dos minutos para estimar el BPM, la posición del pulso y el espectro.
2. Elige un preset, los compases y los puntos de salida y entrada. Los submenús **Volumen**, **Ecualizador**, **Filtrar**, **Efectos** y **Bucles** controlan el procesamiento del audio. El botón de lápiz permite editar tres puntos por pista para volumen, graves o filtro.
   Arrastra horizontalmente la pista superior o inferior en la gráfica para mover su punto de mezcla. En el espectro, usa la rueda para ampliar y arrastra para recorrer las frecuencias.
3. Pulsa **Escuchar** para oír la transición con un tramo antes y después. Con la sincronización activada, al sugerir puntos se alinean los pulsos estimados. Empalme ajusta también la velocidad de B para igualar el BPM de A, lo que afecta el tono. La duración en compases presupone cuatro pulsos por compás.
4. Usa **Guardar** para guardar un proyecto `.empalme`. El proyecto contiene los controles de mezcla y las rutas locales de las canciones. Conserva los archivos de audio en sus ubicaciones para volver a abrirlo.

Los presets combinan curvas y efectos implementados en Empalme. Los archivos compatibles dependen de los códecs disponibles en Windows. El procesamiento de audio es local.

## Código fuente

- `src/Empalme.Windows` contiene la interfaz, los selectores de archivos, el guardado de proyectos y la reproducción.
- `src/Empalme.Audio` contiene el análisis espectral y de tempo, las curvas y el renderizado de la mezcla.
