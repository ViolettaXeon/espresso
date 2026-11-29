# Empalme

Editor de transiciones para mezclar dos canciones de tu biblioteca local en un PC.

## Cómo usarlo

1. Descarga `empalme.html` y ábrelo con Chrome o Edge.
2. Carga un archivo de audio en cada pista. La app estima el BPM y muestra la forma de onda y el espectro.
3. Ajusta el inicio del fundido en A, la entrada de B y la duración. Pulsa **Escuchar transición**.

El procesamiento se realiza en el navegador y funciona sin conexión. El BPM ayuda a sugerir el fundido y la reproducción conserva el tempo original de cada pista.

## Desarrollo

Modifica `empalme.html` y vuelve a abrirlo en el navegador. La app usa Web Audio API y funciona sin dependencias.
