# Recortar Videos (Android)

App sencilla para Android que hace solo dos cosas:

- **Recortar la duración** del video (elige inicio y fin).
- **Recortar la imagen**: 1:1, 9:16, 16:9, 4:5, 4:3 o **libre**.

Todo se procesa en el teléfono, con el codificador de video por hardware (Media3 Transformer).
La app no tiene permiso de internet: nada se sube a ningún lado.
Si solo cortas la duración, casi no se recodifica el video, así que es casi instantáneo.

Los videos se guardan en la galería, en `Movies/Recortes`.

Requiere Android 10 o superior.

## Descargar el APK

Cada cambio en GitHub compila el APK automáticamente:
pestaña **Actions** → la última ejecución de **Compilar APK** → al final, en *Artifacts*, descarga
`RecortarVideos-apk` (es un .zip con el `.apk` dentro). Ábrelo en el teléfono y permite
"instalar apps de fuentes desconocidas".
