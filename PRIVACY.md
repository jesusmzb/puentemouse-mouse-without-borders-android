# Política de privacidad de PuenteMouse

_Última actualización: 25 de noviembre de 2026_

PuenteMouse es una app para Android que permite controlar un tablet o un teléfono con el mouse, el teclado y el portapapeles de un PC con Windows que usa Mouse Without Borders de Microsoft PowerToys. Esta política explica qué datos usa la app y para qué.

## Resumen

- PuenteMouse **no recopila, no guarda en servidores y no comparte** datos personales.
- No tiene cuentas de usuario, publicidad, analíticas ni rastreadores.
- Solo se comunica con **el PC que tú eliges en tu red local**, y esa conexión va cifrada.

## Qué datos usa la app y para qué

| Dato | Para qué se usa | Dónde se guarda |
|---|---|---|
| Dirección IP y nombre de tu PC | Conectarse a tu PC | Solo en el dispositivo |
| Clave de seguridad de Mouse Without Borders | Cifrar la conexión con tu PC | Solo en el dispositivo, cifrada con el almacén de claves de Android |
| Nombre del dispositivo en Mouse Without Borders | Que tu PC lo reconozca | Solo en el dispositivo |
| Movimientos, clics y teclas en el modo «Controlar el PC» | Controlar tu PC desde el dispositivo | No se guardan: se envían directamente a tu PC |
| Texto copiado (portapapeles) | Compartirlo entre el dispositivo y tu PC cuando copias algo | No se guarda: se envía directamente a tu PC |

## Búsqueda del PC en la red

Para encontrar tu PC, la app comprueba las direcciones de tu red WiFi local y pregunta su nombre a los equipos que tienen Mouse Without Borders activo. Esta búsqueda no sale de tu red local.

## Uso del servicio de accesibilidad

PuenteMouse usa la API de accesibilidad de Android **solo** para que tu PC controle el dispositivo:

- dibujar un puntero en la pantalla y convertir los clics y movimientos del mouse en toques y gestos;
- escribir en el campo de texto activo lo que tecleas en el PC;
- leer el texto que seleccionas al copiar, para enviarlo al portapapeles de tu PC;
- recibir las teclas de un teclado físico conectado al dispositivo, solo para detectar el atajo Ctrl + Alt + P y, mientras usas el modo «Controlar el PC», enviarlas a tu PC. No se guardan ni se registran.

La app pide tu consentimiento explícito antes de que actives este permiso. No usa la accesibilidad para recopilar datos, mostrar anuncios ni para ningún otro fin. Puedes desactivarla cuando quieras en Ajustes › Accesibilidad.

## Notificaciones e inicio

Si lo permites, la app muestra una única notificación cuando Android no la vuelve a iniciar al encender el dispositivo o al actualizarse, para que puedas reactivarla. No envía publicidad ni otras notificaciones.

## Terceros

PuenteMouse no envía datos a terceros. La conexión se establece únicamente entre tu dispositivo y tu PC.

## Niños

La app no está dirigida a menores de 13 años y no recopila datos de nadie.

## Eliminar tus datos

Todos los datos están en tu dispositivo. Para borrarlos, desinstala la app o ve a Ajustes › Apps › PuenteMouse › Almacenamiento › Borrar datos.

## Contacto

Para cualquier consulta sobre privacidad, abre un _issue_ en el repositorio del proyecto: https://github.com/jesusmzb/puentemouse-mouse-without-borders-android/issues

---

PuenteMouse es una app independiente compatible con Mouse Without Borders. No está afiliada a Microsoft ni cuenta con su respaldo. Mouse Without Borders y PowerToys son marcas de Microsoft Corporation.
