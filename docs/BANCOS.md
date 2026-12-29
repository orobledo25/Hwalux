# Si tu app del banco da un aviso o se cierra

[English](BANKS.md) · [Volver al README](../README.es.md)

Algunas apps de bancos, como Nu, enseñan un aviso o se cierran cuando el teléfono tiene encendido un **servicio de accesibilidad**, sea de la app que sea. Es una protección suya: hay apps malas que usan ese permiso para espiar.

Hwalux lo usa para el gesto, el reloj del bloqueo y la cápsula. No lee textos ni lo que escribes. Para animar el cierre de una app toma una imagen de ella, que se queda solo en la memoria del teléfono, media hora como mucho, y nunca se guarda ni se envía. Está explicado en la [página de privacidad](../PRIVACIDAD.md), y puedes comprobarlo en el código.

Desde Hwalux 2.0, en teléfonos Huawei, marcas tu banco una vez y Hwalux **apaga su servicio solo** al abrirlo. Para volver a encenderlo tienes dos formas: con los botones de volumen, sin computadora, o automática.

## Primero, marca tu banco

En los ajustes de Hwalux entra en **Sistema → Permisos** y, en *Apps de bancos*, enciende las tuyas. Si no ves la tuya, toca *Elegir otra app*.

Mientras Hwalux está en pausa no tendrás su gesto, el reloj del bloqueo ni la cápsula. Tu escritorio, tus widgets y tus iconos siguen igual.

<a id="volumen"></a>

## Opción 1: con los botones de volumen, sin computadora

**Se prepara una sola vez**

1. En los ajustes del teléfono entra en **Accesibilidad** → *Acceso directo a Accesibilidad* y enciéndelo.
2. En *Seleccionar funciones*, elige **Hwalux: gestos**.

**Cada vez que uses el banco**

1. Ábrelo: Hwalux se apaga solo.
2. Al salir, mantén los dos botones de volumen unos 3 segundos y Hwalux vuelve. La primera vez, el teléfono te pedirá confirmarlo.

<a id="automatico"></a>

## Opción 2: automática, con una computadora una sola vez

Hwalux también se enciende solo cuando vuelves al escritorio, sin tocar nada. Android no deja que una app encienda sola su servicio, así que necesita un permiso que se da desde una computadora. Está en Hwalux 1.1.14 o posterior, en teléfonos Huawei. **No hace falta instalar nada más en el teléfono**; si ya usas Shizuku, también [puedes darlo con él](#shizuku).

**En el teléfono**

1. Ajustes → *Acerca del teléfono* → toca 7 veces *Número de compilación*.
2. Busca *Opciones de desarrollador* y enciende **Depuración USB**.

**En la computadora (Windows)**

3. Descarga *SDK Platform-Tools* de la [página oficial de Android](https://developer.android.com/tools/releases/platform-tools) y descomprímelo.
4. Abre la carpeta `platform-tools`, haz clic en su barra de direcciones, escribe `cmd` y presiona Enter.
5. Conecta el teléfono con el cable y acepta en su pantalla *¿Permitir depuración USB?*
6. Escribe esto. Debe salir un número seguido de `device`:

   ```
   adb devices
   ```

7. Pega esto. Si no responde nada, salió bien:

   ```
   adb shell pm grant com.hwalux.launcher android.permission.WRITE_SECURE_SETTINGS
   ```

**De vuelta en Hwalux**

8. En los ajustes de Hwalux entra en **Sistema → Permisos**. En *Cómo se vuelve a encender* debe decir *Listo*.
9. Apaga la *Depuración USB* y desconecta el cable. El permiso se conserva aunque reinicies o actualices; solo se repite si desinstalas Hwalux.

### Qué hace ese permiso

Deja cambiar ajustes protegidos del teléfono. Hwalux lo usa para dos cosas: apagar y encender su propio servicio, y ocultar los iconos de la barra de estado que elijas. No toca los servicios de otras apps. Para quitárselo:

```
adb shell pm revoke com.hwalux.launcher android.permission.WRITE_SECURE_SETTINGS
```

<a id="shizuku"></a>

## Si prefieres usar Shizuku

[Shizuku](https://shizuku.rikka.app/) es una app aparte, gratuita, que puede dar ese mismo permiso. Si el menú de tu teléfono no trae *Depuración inalámbrica*, como pasa en Huawei, también necesita una computadora para arrancar. Para la pausa de los bancos, la opción 2 es más corta.

1. Haz los pasos 1 a 6 de la [opción 2](#automatico) e instala Shizuku en el teléfono.
2. En la ventana de la computadora escribe:

   ```
   adb shell
   ```

3. Pega esta línea completa (Shizuku 13.6 o posterior):

   ```
   pm_path=$(pm path moe.shizuku.privileged.api) && apk_path=${pm_path#package:} && $(dirname $apk_path)/lib/*/libshizuku.so
   ```

4. Abre Shizuku. Arriba debe decir que está en ejecución.
5. En los ajustes de Hwalux entra en **Sistema → Permisos** → *Automático, sin tocar nada*, toca *Dar el permiso* y acepta.

Hwalux conserva el permiso aunque Shizuku se cierre o lo desinstales.

**Para que Shizuku no se cierre**, si lo usas para otras cosas, en *Opciones de desarrollador*:

- Enciende *Permitir depuración ADB en modo Solo carga*.
- Enciende *Desactivar tiempo de espera de autorización de ADB*.
- Deja la configuración USB en *Solo carga* o *Sin transferencia de datos*.
- No apagues la *Depuración USB*.

Además, permite que Shizuku funcione en segundo plano en los ajustes de batería. Aun así puede cerrarse alguna vez, y siempre se cierra al reiniciar el teléfono: entonces repite los pasos 2 y 3.

<a id="a-mano"></a>

## Si tienes una versión anterior a la 2.0

Lo más fácil es [actualizar](https://github.com/orobledo25/Hwalux/releases/latest). Si no puedes, apágalo a mano: en los ajustes del teléfono entra en **Accesibilidad** → *Servicios instalados* (o *Apps instaladas*) → **Hwalux**, apágalo antes de abrir el banco y enciéndelo al terminar.

## Si sigue sin abrir

- **¿Tienes instalado Shizuku?** Algunas apps no lo aceptan, ni apagado. Puedes desinstalarlo: Hwalux conserva el permiso.
- **¿Tienes encendido otro servicio de accesibilidad?** Hwalux solo apaga el suyo.
- **¿Nada de eso?** [Cuéntalo aquí](../../../issues) con el modelo de tu teléfono y el nombre de la app. No incluyas datos de tu cuenta.
