# Hwalux Launcher

**Un escritorio para Android hecho de cristal y luz.** El cristal refracta de verdad lo que tiene detrás, la luz se mueve al inclinar el teléfono y cada animación está dibujada para seguir el ritmo de las pantallas de 120 Hz.

[English](README.md) · [Gestos naturales](docs/GESTOS.md) · [Shizuku](docs/SHIZUKU.es.md) · [Privacidad](PRIVACIDAD.md) · [Cambios](CHANGELOG.md) · [Colaborar](CONTRIBUTING.md) · [❤ Donar](#donar)

> Proyecto independiente, sin relación con Huawei. Nació en un teléfono Huawei con EMUI 16 y es donde más se prueba.

<p align="center">
<a href="https://github.com/orobledo25/Hwalux/raw/main/docs/es/hwalux.mp4"><img src="docs/es/preview.webp" width="800" alt="Hwalux grabado en un teléfono real: luz, widgets en pila, carpetas, polvo y bloqueo"></a><br>
<a href="https://github.com/orobledo25/Hwalux/raw/main/docs/es/hwalux.mp4"><b>⬇ Descargar el video completo (74 s, grabado en el teléfono, con sonido, 5 MB)</b></a>
</p>

<p align="center">
<img src="docs/es/home.jpg" width="190" alt="Tu escritorio, de cristal">
<img src="docs/es/light.jpg" width="190" alt="Luz inmersiva: se mueve al inclinar el teléfono">
<img src="docs/es/folders.jpg" width="190" alt="Carpetas grandes">
<img src="docs/es/your-way.jpg" width="190" alt="A tu tamaño, a tu manera">
</p>

## Qué hace

**Escritorio**
- Carpetas, dock y widgets de cristal que desenfocan y refractan el fondo real que tienen detrás.
- Fondo de luz inmersiva con trece paletas, o tu propia foto.
- Carpetas grandes que cambian de tamaño arrastrando una esquina, widgets apilables y cajón de apps con buscador.
- Ordena tus apps por categorías, y se puede deshacer.
- «Tu día»: una tarjeta que cambia con el momento, con el tiempo, tus citas, tu alarma y la batería. Arrastra el sol por su arco para ver lo que viene.
- Widgets de reloj (de cristal, analógico y digital), mapa, clima, calendario, música, notas, foto, batería y «cristal vivo».
- Panel opcional a la izquierda de la primera página, con los widgets que elijas.
- Copia de seguridad de todo el escritorio en un archivo.

**Pantalla de bloqueo** (opcional)
- Reloj a pantalla completa en cuatro estilos (Columnas, Esbelto, Gotas y Bloque), de cristal plano o con relieve, o sólido, con avisos, música, linterna y cámara. Mantén pulsado un sitio vacío para personalizarlo.
- Efecto de profundidad: la persona de tu foto queda delante de los números. Se calcula en el teléfono, sin internet.

> [!NOTE]
> **El reloj del bloqueo se pone delante de la pantalla de bloqueo de Huawei, que queda oculta detrás.** La seguridad sigue siendo la del teléfono: al deslizar hacia arriba, te pide la huella o el PIN como siempre. Solo aparece si el teléfono tiene PIN, patrón o contraseña, y nunca encima de una llamada.

**Panel de avisos y controles** (opcional, experimental)
- Tus avisos en cristal, con respuesta en la misma tarjeta. «Borrar todo» se los lleva en un remolino.
- Controles al bajar por la derecha: Wi-Fi, Bluetooth, linterna, música, brillo y volumen. El panel del teléfono sigue a un toque.
- Con Shizuku en ejecución y autorizado, toca Wi-Fi o Bluetooth para encenderlo o apagarlo. Mantén pulsado Wi-Fi para elegir una red o Bluetooth para abrir sus ajustes.
- Tú eliges qué botones redondos salen y en qué orden.
- Con el teléfono de lado, los avisos y los controles salen a la vez, también sobre un video a pantalla completa.
- Barra de volumen de cristal junto a los botones laterales, también en llamadas.

**Gestos y cápsula** (opcional)
- La ventana de la app sigue al dedo al subir desde la barra y vuelve a su icono. *Solo en teléfonos Huawei.*
- Doble toque en un hueco vacío para bloquear.
- Botón para girar la pantalla solo una vez, sin quitar el bloqueo de giro.
- Cápsula alrededor de la cámara frontal con tu música, temporizadores, descargas y rutas.

<p align="center">
<img src="docs/es/reorder.jpg" width="190" alt="Mueve uno y todos hacen sitio">
<img src="docs/es/dust.jpg" width="190" alt="Desinstala una app y se hace polvo">
<img src="docs/es/unlock.jpg" width="190" alt="Desbloquea y la luz te recibe">
<img src="docs/es/gesture.jpg" width="190" alt="Suelta la app y vuelve a su icono">
<img src="docs/es/lock-screen.jpg" width="190" alt="Tu bloqueo, de cristal">
<img src="docs/es/music.jpg" width="190" alt="Tu música sobre la cámara">
</p>

*Las imágenes son recreaciones con datos de muestra.*

Todo es gratis. No hay anuncios, cuentas ni estadísticas de uso. Solo se conecta a internet para pedir el clima, para preguntar a GitHub una vez al día como mucho si hay una versión nueva (las dos cosas se pueden apagar) y para dibujar el widget de mapa si lo pones.

### Iconos

**Hwalux no incluye paquetes de iconos.** Muestra el icono de cada app, los de un paquete que tengas instalado o, en Huawei, los del tema que tengas aplicado. Puedes cambiar su tamaño y su forma, y guardar los del tema actual para conservarlos aunque cambies de tema. Los iconos de colores de las imágenes son solo ilustraciones.

## Requisitos

- Android 13 o posterior. El cristal usa sombreadores AGSL, que las versiones anteriores no tienen.
- El efecto de profundidad necesita un teléfono ARM de 64 bits.

| Teléfono | Estado |
|---|---|
| Huawei, EMUI 16 | En uso a diario. Todas las funciones |
| Honor Magic 6 Lite, MagicOS | Probado por encima. Sin el gesto de subir desde la barra |
| Huawei, EMUI 15 o anterior | No se instala: usan Android 12 y Hwalux necesita Android 13 o posterior |
| Otras marcas | Sin probar. [Cuéntanos cómo te va](../../issues) |

> [!WARNING]
> Hwalux necesita **Android 13 o posterior**, así que **no se instala en EMUI 15 ni en versiones anteriores**, que usan Android 12: el teléfono dice que la app no es compatible o que no se pudo instalar. Solo se ha probado en **EMUI 16** y en un **Honor Magic 6 Lite con MagicOS**. En otros teléfonos con Android 13 o posterior puede que fallen algunas funciones, sobre todo el gesto desde la barra y el reloj del bloqueo. Si lo pruebas, ten a mano cómo volver a tu launcher (abajo) y [cuéntanos cómo te fue](../../issues).

## Instalar

1. Descarga el APK desde [Releases](../../releases) y ábrelo en el teléfono.
2. Abre **Hwalux Launcher** y sigue la presentación.
3. Si te convence, elígelo como launcher predeterminado desde sus ajustes: **Sistema** → *Elegir launcher predeterminado*.

Para volver atrás, entra en los ajustes de Hwalux → **Sistema** y vuelve al launcher del teléfono, o simplemente desinstálalo.

## Cómo se usa

**En el día a día**

| Para… | Haz esto |
|---|---|
| Abrir el menú principal | Mantén pulsado un hueco vacío del escritorio |
| Crear una carpeta | Arrastra una app sobre otra |
| Añadir apps a una carpeta | Ábrela y toca el **+** de cristal del final |
| Agrandar una carpeta | Arrastra una de sus esquinas |
| Sacar el widget de una app | Mantén pulsado su icono y arrastra el tirador de la esquina |
| Agrandar un widget | Mantenlo pulsado → **Tamaño** y arrastra una esquina |
| Apilar widgets | Mantén pulsado un widget → **Apilar** |
| Abrir el cajón de apps | Desliza en el escritorio. La dirección se elige en **Ajustes → Gestos** |
| Ordenarlo todo | Menú principal → **Organizar apps**. Se puede deshacer |
| Cambiar la luz, la foto o el cristal | **Ajustes → Aspecto** |
| Guardar o pasar tu escritorio | **Ajustes → Sistema → Copia de seguridad** |

**Funciones opcionales**

La mayoría viene apagada. Hwalux te lleva al ajuste del teléfono que necesita cada una.

| Función | Dónde se enciende |
|---|---|
| Reloj del bloqueo | **Ajustes → Bloqueo → Pantalla**. Desliza hacia arriba para desbloquear |
| Personalizar el bloqueo | Mantén pulsado un sitio vacío y toca **Personalizar**, o **Ajustes → Bloqueo** |
| Efecto de profundidad | **Ajustes → Aspecto**, con el reloj del bloqueo encendido y una foto tuya en esa pantalla |
| Cápsula: música, temporizadores, descargas y rutas | **Ajustes → Inicio → Cápsula**. Tócala para abrir los controles y desliza hacia arriba para cerrarla |
| Gesto desde la barra y doble toque para bloquear | **Ajustes → Gestos** |
| Botón para girar | **Ajustes → Gestos**. Con el giro bloqueado, pon el teléfono de lado y tócalo |
| Ver o activar un permiso | **Ajustes → Sistema → Permisos** |
| Ocultar iconos de la barra de estado | **Ajustes → Gestos → Barras del sistema**, con Shizuku (opcional) o una computadora |
| Animaciones de las apps | **Ajustes → Sistema → Shizuku**. Activa por separado la ventana real al abrir y cerrar, los recientes de EMUI y mantener la app activa durante el gesto. |
| Iconos junto a la cápsula | **Ajustes → Sistema → Shizuku**. Elige qué iconos ocultar mientras aparece la cápsula. |
| Pausar el servicio en apps de bancos | **Ajustes → Sistema → Permisos**. No necesita computadora; con el permiso de arriba, vuelve solo |
| Panel de widgets | **Ajustes → Gestos**. Desliza a la derecha en la primera página para abrirlo |
| Globos en los iconos | **Ajustes → Bloqueo → Avisos** |
| Panel de avisos (experimental) | **Ajustes → Bloqueo → Avisos**. Desliza hacia abajo desde la izquierda de la cámara |
| Panel de controles (experimental) | **Ajustes → Bloqueo → Avisos**, con el panel de avisos encendido. Desliza hacia abajo desde la derecha |
| Botones del panel de controles | El dibujo pequeño junto a la hora, en el propio panel |
| Volumen de cristal con los botones laterales | **Ajustes → Bloqueo → Avisos** |
| Aviso de versiones nuevas | **Ajustes → Sistema → General**. No descarga nada por su cuenta |
| Clima | **Ajustes → Inicio → Clima**, con tu ubicación aproximada o una ciudad que elijas |

> **¿Tienes un Huawei?** Sigue la [guía de gestos naturales](docs/GESTOS.md): cuatro pasos para que la ventana de la app siga a tu dedo y vuelva a su icono, y los ajustes con los que se ve más fluido.

> **¿Cómo activo Shizuku?** [Guía con cable USB o depuración inalámbrica](docs/SHIZUKU.es.md). Incluye cómo autorizar a Hwalux y probar las tres animaciones.

> **¿Tu app del banco da un aviso o se cierra?** Sigue la [guía de apps de bancos](docs/BANCOS.md): Hwalux se apaga solo al abrirla y vuelve con los botones de volumen, sin computadora, o de forma automática.

**Si algo falla.** Si el escritorio se cierra por error dos veces en dos minutos, Hwalux te devuelve al launcher del teléfono. Para volver a activarlo, abre sus ajustes → **Sistema** y entra al escritorio de Hwalux.

### Sobre los permisos

Todos son opcionales y los das tú.

| Permiso | Para qué sirve |
|---|---|
| Servicio de accesibilidad | Dibujar el gesto de subir desde la barra, el doble toque para bloquear, el reloj del bloqueo, la cápsula, los paneles y el volumen de cristal. No lee textos ni lo que escribes. Si enciendes el volumen con los botones laterales, Android le entrega también las teclas: Hwalux solo mira las dos de volumen |
| Acceso a notificaciones | Los globos de los iconos, los avisos y la música en el bloqueo, el panel de avisos, la cápsula y el widget de música |
| Ubicación aproximada | El clima y el widget de mapa de tu zona. También puedes elegir una ciudad a mano |
| Calendario | Opcional: enseña tus eventos en los widgets de calendario y «Tu día». Solo se leen en el teléfono y no salen de él |
| Modificar ajustes del sistema | Opcional: solo para mover el brillo y fijar o soltar el giro desde los paneles |
| Dispositivos cercanos (Bluetooth) | Opcional: solo para que el teléfono te pregunte si enciende o apaga el Bluetooth desde el panel de controles |
| Shizuku | Opcional. Permite controlar las conexiones, animar las ventanas reales y ocultar iconos durante la cápsula. También permite conceder el permiso para reactivar los gestos al volver de una app bancaria. |
| Fotos | Opcional: solo para el widget de Galería de Huawei, que las busca desde dentro de Hwalux. Hwalux no las mira, guarda ni envía |

Algunos teléfonos bloquean estos permisos en las apps instaladas desde un archivo. Si te pasa, abre la información de la app en los ajustes del teléfono y busca *Permitir ajustes restringidos* en el menú.

## Apoya el proyecto

- Dale una estrella al repositorio: ayuda a que más gente lo encuentre.
- [Cuenta problemas e ideas](../../issues), sobre todo desde teléfonos que no hemos probado.

### Donar

Hwalux es gratis, está completo y no tiene anuncios. ¿Te interesa ayudar a que llegue a más personas y a más plataformas? Puedes donar de dos formas:

- **[☕ Ko-fi](https://ko-fi.com/rosso25)**: con tarjeta o PayPal, sin crear una cuenta.
- **[❤ GitHub Sponsors](https://github.com/sponsors/orobledo25)**: si ya tienes cuenta de GitHub.

En las dos eliges la cantidad y si es una sola vez o cada mes. También las encuentras en el botón **Sponsor**, en la parte de arriba de este repositorio.

Donar es opcional: no desbloquea nada, porque ya está todo incluido.

## Compilar

Todavía no hay compilación con Gradle: el script llama a las herramientas directamente. Por ahora funciona en **Windows con Git Bash**.

1. Instala el JDK 17 o posterior.
2. Crea una carpeta para las herramientas y descomprime esto dentro:

   | Carpeta | Contenido |
   |---|---|
   | `bt/` | [Android build-tools 36](https://dl.google.com/android/repository/build-tools_r36_windows.zip) |
   | `pf/` | [Android platform 36](https://dl.google.com/android/repository/platform-36_r02.zip) |
   | `kotlinc/` | [Compilador de Kotlin 2.2.21](https://github.com/JetBrains/kotlin/releases/tag/v2.2.21) |

3. Ejecuta `bash tools/build-apk-win.sh /c/ruta/de/las/herramientas`. El APK queda en `relases/`.

La primera vez se crea una firma local en `.firma/`. Un APK firmado con ella no puede actualizar al publicado: desinstala antes ese. Para tener los dos, compila una copia con su propio identificador: `bash tools/build-apk-win.sh /c/ruta/de/las/herramientas com.ejemplo.hwalux salida`.

Con `HWALUX_TIENDA=1` sale una edición reducida, `com.hwalux.home`, sin el servicio de accesibilidad, el bloqueo ni el modelo de profundidad.

## El código

Kotlin sin ningún framework de interfaz: vistas, `RenderNode`, `RenderEffect` y AGSL. Los comentarios del código están en español; los avisos y las propuestas de cambio pueden ir en español o en inglés. Todo está en [`app/src/main/java/com/hwalux/launcher`](app/src/main/java/com/hwalux/launcher).

| Empieza por | Para ver |
|---|---|
| `HomeView.kt` | Escritorio, carpetas, arrastre, apertura y cierre de apps |
| `GlassMaterial.kt` | El sombreador del cristal |
| `AppDrawer.kt` | Cajón de apps |
| `LockActivity.kt` | Pantalla de bloqueo |
| `RecentsGesture.kt` | Servicio de accesibilidad y gestos |

## Licencia

Hwalux es software libre con licencia [GNU GPL v3.0](LICENSE). Puedes usarlo, estudiarlo, cambiarlo y compartirlo; si repartes una versión modificada, tienes que compartir su código con la misma licencia.

El nombre «Hwalux» y su logotipo no entran en esa licencia: ponle otro nombre y otro icono a las versiones modificadas.

Incluye componentes y datos de terceros, detallados en [THIRD_PARTY.md](THIRD_PARTY.md).
