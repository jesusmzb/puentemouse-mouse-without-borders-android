# Lo que tienes que hacer tú en Play Console

Estas tareas solo las puede hacer el titular de la cuenta de desarrollador.

## 1. Cuenta y app
1. Crea o usa tu cuenta de desarrollador de Google Play (pago único de 25 USD y verificación de identidad).
   Las cuentas personales nuevas tienen que hacer una **prueba cerrada con al menos 12 testers durante 14 días** antes de poder publicar en producción.
2. Crea la app: nombre «PuenteMouse: cliente MWB», idioma predeterminado Español, tipo App, gratis.
3. Activa la **firma de apps de Google Play** (recomendado) y sube `app-release.aab`. Tu clave de `signing/release.jks` quedará como clave de subida.

## 2. Contenido de la app (Política › Contenido de la app)
- **Política de privacidad**: URL pública de `PRIVACY.md` (por ejemplo en GitHub).
- **Acceso a la app**: «Todas las funciones están disponibles sin restricciones de acceso». En las instrucciones para revisión explica que hace falta un PC con Windows y PowerToys (ver texto abajo).
- **Anuncios**: No contiene anuncios.
- **Clasificación de contenido**: cuestionario IARC → categoría «Utilidad, productividad, comunicación u otro»; todas las respuestas «No».
- **Público objetivo**: 18+ (o 13+). No dirigida a niños.
- **Seguridad de los datos**: «No se recopilan datos» y «No se comparten datos». Datos cifrados en tránsito: Sí. Los usuarios pueden pedir que se borren: los datos solo están en el dispositivo (desinstalar).
- **Permisos de la API de accesibilidad** (formulario de declaración): ver texto abajo. **No** marques la app como herramienta de accesibilidad. Hace falta un **vídeo** (en YouTube, oculto) que empiece abriendo la app y muestre la divulgación, el consentimiento, la activación en Ajustes y la función en uso (mover el mouse del PC al tablet).
- **Apps de gobierno / financieras / salud**: No aplica.

### Texto para la declaración de la API de accesibilidad
> PuenteMouse no es una herramienta de accesibilidad (isAccessibilityTool=false). Usa AccessibilityService para el control remoto del dispositivo desde el PC del propio usuario en su red local, mediante el protocolo de Mouse Without Borders de Microsoft PowerToys:
> - dispatchGesture: convierte clics, arrastres y rueda del mouse del PC en toques y gestos;
> - superposición TYPE_ACCESSIBILITY_OVERLAY: dibuja el puntero del mouse;
> - AccessibilityInputConnection (flagInputMethodEditor): escribe en el campo activo lo que el usuario teclea en su PC;
> - eventos de selección de texto y clic: leen solo el texto que el usuario selecciona y copia, para enviarlo al portapapeles de su PC;
> - filtrado de teclas (flagRequestFilterKeyEvents): solo teclas de un teclado físico, para el atajo Ctrl+Alt+P que abre el modo «Controlar el PC» y, con ese modo abierto, para enviar las teclas al PC del usuario. No se guardan.
> La app no actúa de forma autónoma: solo reproduce las entradas que el usuario envía desde su PC (o desde el mouse y el teclado conectados al tablet); no toma decisiones ni ejecuta acciones por su cuenta.
> Antes de pedir el permiso, la app muestra una divulgación destacada con aceptación explícita. No se recopilan ni se comparten datos; la comunicación es cifrada y solo con el PC que el usuario configura.

### Instrucciones para la revisión
> Para probar la app hace falta un PC con Windows 10/11 con Microsoft PowerToys y Mouse Without Borders activado, en la misma WiFi. Al abrir la app, un asistente busca el PC, pide la clave de seguridad (PowerToys › Mouse Without Borders › Clave de seguridad) y el permiso de accesibilidad, con su explicación previa.

## 3. Ficha de la tienda
Copia los textos de `play/ficha-play-store.md` y sube los gráficos de `play/` (icono 512×512, gráfico 1024×500 y capturas de tablet).

## 4. Revisa antes de publicar
- El nombre «PuenteMouse» es provisional: búscalo en Play para comprobar que no lo use otra app. Se cambia en `android/app/src/main/res/values/strings.xml` (`app_name`).
- El ID de la app es `com.jesusmzb.puentemouse` y es **permanente** una vez publicado.
- Requisito de nivel de API: la app tiene targetSdk 36 (Android 16). Comprueba en Play Console que es el mínimo vigente cuando publiques.
- Guarda una copia de seguridad de la carpeta `signing/` fuera del PC.
