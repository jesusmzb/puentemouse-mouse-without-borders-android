<p align="center"><img src="play/icon-512.png" width="96" alt=""></p>

# PuenteMouse — cliente no oficial de Mouse Without Borders para Android

**Usa el mouse, el teclado y el portapapeles de tu PC con Windows en tu tablet o teléfono Android.**
Compatible con [Mouse Without Borders](https://learn.microsoft.com/windows/powertoys/mouse-without-borders) de Microsoft PowerToys: lleva el puntero al borde de la pantalla del PC y pasa al tablet. Sin cables, sin programas extra en el PC y sin cuentas.

_Use your Windows PC's mouse, keyboard and clipboard on your Android tablet. Joins a PowerToys Mouse Without Borders network as one more machine._

## Funciones

- Clic = toque, mantener = pulsación larga, arrastrar = deslizar en tiempo real, rueda = desplazar, Ctrl + rueda = zoom.
- Teclado del PC con ñ, acentos y AltGr (español de Latinoamérica, español de España, inglés de EE. UU.).
- Portapapeles de texto en los dos sentidos.
- **Control inverso:** el modo «Controlar el PC» convierte la pantalla del tablet en un touchpad (tocar = clic, dos dedos = clic derecho y desplazamiento, tocar dos veces y arrastrar = arrastrar) y envía al PC el mouse y el teclado conectados al tablet. Se vuelve al tablet llevando el puntero del PC a su borde. Atajo desde cualquier app con un teclado físico: Ctrl + Alt + P.
- Desplazamiento suave con dos dedos en el touchpad del PC.
- Atajos: Esc = Atrás, Win o Win+D = Inicio, Alt+Tab o Win+Tab = Recientes, F1 o Win+N = Notificaciones, F2 o Win+A = Ajustes rápidos, ImprPant o Win+Shift+S = captura, teclas de volumen y multimedia.
- Asistente de primer inicio: encuentra el PC en la WiFi, comprueba la clave y explica el permiso que pide.
- Material You (claro/oscuro y colores del fondo de pantalla en Android 12+).

## Requisitos

- PC con Windows 10/11 y [Microsoft PowerToys](https://learn.microsoft.com/windows/powertoys/install) con Mouse Without Borders activado.
- Android 8.0 o superior, en la misma red WiFi que el PC.

## Privacidad

Sin anuncios, sin cuentas, sin analíticas. Todo ocurre en tu red local y la conexión va cifrada con la clave de seguridad de Mouse Without Borders. Ver [PRIVACY.md](PRIVACY.md).

El permiso de accesibilidad se usa solo para el control remoto: dibujar el puntero, convertir los clics en gestos, escribir el texto que tecleas y leer el texto que seleccionas al copiar. La app lo explica y pide consentimiento antes de activarlo.

## Cómo funciona

Mouse Without Borders no tiene una API pública; PuenteMouse implementa su protocolo a partir del código abierto de PowerToys (`src/modules/MouseWithoutBorders`):

- El dispositivo se conecta al puerto de mensajes del PC (**15101**).
- Cada sentido empieza con 16 bytes de sal + 16 de IV; la clave AES-256 sale de PBKDF2-HMAC-SHA512 (clave de seguridad, sal, 100 000 iteraciones). AES-CBC y un primer bloque aleatorio que se descarta.
- Paquetes de 32/64 bytes; byte 1 = suma de control, bytes 2-3 = "número mágico" (SHA-512 de la clave con 50 000 vueltas).
- Handshake con 10 desafíos aleatorios cuya respuesta lleva los valores negados; después, `Hello`/`Heartbeat` con el nombre, y el PC añade el dispositivo a su matriz.
- Mouse: coordenadas 0..65535 y mensajes `WM_*`. Teclado: códigos VK de Windows, traducidos con tablas generadas por `tools/KeymapGen` (ToUnicodeEx). Portapapeles: `"TXT"` + texto en UTF-16LE comprimido con Deflate, en trozos de 48 bytes.
- El PC se encuentra probando el puerto 15101 en la subred y preguntando el nombre por NetBIOS.

Limitaciones: solo texto en el portapapeles (no imágenes ni archivos). Android no deja a una app capturar el mouse ni los toques fuera de su propia pantalla, así que el tablet solo controla el PC con el modo «Controlar el PC» abierto. Los gestos de tres dedos del touchpad del PC (vista de tareas) los procesa Windows y no llegan.

## Compilar

```powershell
cd android
.\gradlew assembleDebug      # APK de prueba
.\gradlew bundleRelease      # AAB para Google Play (necesita signing/keystore.properties)
```

Herramientas:
- `tools/MwbFakeHost` — "PC falso" con las mismas llamadas de .NET que PowerToys; prueba de extremo a extremo por adb: `dotnet run -- <serial-adb>`.
- `tools/KeymapGen` — regenera `Keymaps.java` desde las distribuciones de teclado de Windows.
- `tools/StoreArt` — genera los gráficos de Google Play.

## Licencia

[MIT](LICENSE). Incluye trabajo derivado de PowerToys (MIT, © Microsoft Corporation); ver [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

PuenteMouse es un proyecto independiente, compatible con Mouse Without Borders. No está afiliado a Microsoft ni cuenta con su respaldo. Mouse Without Borders y PowerToys son marcas de Microsoft Corporation.

---
<sub>Hecho por Jesús Zárate · <a href="https://github.com/jesusmzb">@jesusmzb</a></sub>
