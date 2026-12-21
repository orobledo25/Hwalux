# Hwalux Launcher

**Un escritorio para Android hecho de cristal y luz.** El cristal refracta de verdad lo que tiene detrás, la luz se mueve al inclinar el teléfono y cada animación está dibujada para seguir el ritmo de las pantallas de 120 Hz.

[English](README.md) · [Privacidad](PRIVACIDAD.md) · [Cambios](CHANGELOG.md) · [Colaborar](CONTRIBUTING.md)

> Proyecto independiente, sin relación con Huawei. Nació en un teléfono Huawei con EMUI 16 y es donde más se prueba.

## Qué hace

**Escritorio**
- Carpetas, dock y widgets de cristal que desenfocan y refractan el fondo real que tienen detrás.
- Fondo de luz inmersiva con nueve paletas, o tu propia foto.
- Carpetas grandes, widgets apilables, cambio de tamaño arrastrando una esquina y cajón de apps con buscador.
- Ordena tus apps por categorías, y se puede deshacer.
- Widgets de reloj, clima, batería y «cristal vivo».
- Copia de seguridad de todo el escritorio en un archivo.

**Pantalla de bloqueo** (opcional)
- Reloj de cristal a pantalla completa con varias formas, avisos, música, linterna y cámara.
- Efecto de profundidad: la persona de tu foto queda delante de los números. Se calcula en el teléfono, sin internet.

**Gestos y música** (opcional)
- La ventana de la app sigue al dedo al subir desde la barra y vuelve a su icono. *Solo en teléfonos Huawei.*
- Doble toque en un hueco vacío para bloquear.
- Cápsula de música alrededor de la cámara frontal.

Todo es gratis. No hay anuncios, cuentas ni estadísticas de uso. Solo se conecta a internet para pedir el clima, y eso se puede apagar.

## Requisitos

- Android 13 o posterior. El cristal usa sombreadores AGSL, que las versiones anteriores no tienen.
- El efecto de profundidad necesita un teléfono ARM de 64 bits.

| Teléfono | Estado |
|---|---|
| Huawei, EMUI 16 | En uso a diario. Todas las funciones |
| Honor, MagicOS | Probado por encima. Sin el gesto de subir desde la barra |
| Otras marcas | Sin probar. [Cuéntanos cómo te va](../../issues) |

## Instalar

1. Descarga el APK desde [Releases](../../releases) y ábrelo en el teléfono.
2. Abre **Hwalux Launcher** y sigue la presentación.
3. Si te convence, elígelo como launcher predeterminado desde sus ajustes (**Sistema**).

Para volver atrás, entra en los ajustes de Hwalux → **Sistema** y vuelve al launcher del teléfono, o simplemente desinstálalo.

### Sobre los permisos

Todos son opcionales y los das tú.

| Permiso | Para qué sirve |
|---|---|
| Servicio de accesibilidad | Dibujar el gesto de subir desde la barra, el doble toque para bloquear, el reloj del bloqueo y la cápsula de música. No lee textos ni lo que escribes |
| Acceso a notificaciones | Los globos de los iconos, y los avisos y la música en el bloqueo |
| Ubicación aproximada | El clima de tu zona. También puedes elegir una ciudad a mano |

Algunos teléfonos bloquean estos permisos en las apps instaladas desde un archivo. Si te pasa, abre la información de la app en los ajustes del teléfono y busca *Permitir ajustes restringidos* en el menú.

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
