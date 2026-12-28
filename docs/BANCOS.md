# Si tu app del banco da un aviso o se cierra

[English](BANKS.md) · [Volver al README](../README.es.md)

Algunas apps de bancos, como Nu, enseñan un aviso o se cierran cuando el teléfono tiene encendido un **servicio de accesibilidad**, sea de la app que sea. Es una protección suya: hay apps malas que usan ese permiso para espiar.

Hwalux lo usa para el gesto, el reloj del bloqueo y la cápsula. No lee textos ni lo que escribes. Para animar el cierre de una app toma una imagen de ella, que se queda solo en la memoria del teléfono, media hora como mucho, y nunca se guarda ni se envía. Está explicado en la [página de privacidad](../PRIVACIDAD.md), y puedes comprobarlo en el código.

Tienes dos formas de evitar el aviso.

## Opción 1: a mano, sin computadora

1. En los ajustes del teléfono, busca **Accesibilidad**.
2. Entra en *Servicios instalados* (o *Apps instaladas*) y toca **Hwalux**.
3. Apágalo y abre tu banco.
4. Al terminar, vuelve al mismo lugar y enciéndelo.

Mientras está apagado no tendrás el gesto de Hwalux, el reloj del bloqueo ni la cápsula. Tu escritorio, tus widgets y tus iconos siguen igual.

<a id="automatico"></a>

## Opción 2: automática, con una computadora una sola vez

Hwalux apaga su servicio al abrir las apps que elijas y lo enciende cuando vuelves al escritorio. Android no deja que una app encienda sola su servicio, así que necesita un permiso que se da desde una computadora. Está en Hwalux 1.1.14 o posterior, en teléfonos Huawei. **No hace falta instalar nada más en el teléfono**; si ya usas Shizuku, también [puedes darlo con él](#shizuku).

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

8. En los ajustes de Hwalux entra en **Permisos** y, en *Apps de bancos*, enciende las tuyas.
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
5. En los ajustes de Hwalux entra en **Permisos** → *Apps de bancos* → *Falta un permiso para encenderlo solo*, toca *Con Shizuku* y acepta.
6. Vuelve a **Permisos** y enciende tus bancos.

Hwalux conserva el permiso aunque Shizuku se cierre o lo desinstales.

**Para que Shizuku no se cierre**, si lo usas para otras cosas, en *Opciones de desarrollador*:

- Enciende *Permitir depuración ADB en modo Solo carga*.
- Enciende *Desactivar tiempo de espera de autorización de ADB*.
- Deja la configuración USB en *Solo carga* o *Sin transferencia de datos*.
- No apagues la *Depuración USB*.

Además, permite que Shizuku funcione en segundo plano en los ajustes de batería. Aun así puede cerrarse alguna vez, y siempre se cierra al reiniciar el teléfono: entonces repite los pasos 2 y 3.

## Si sigue sin abrir

- **¿Tienes instalado Shizuku?** Algunas apps no lo aceptan, ni apagado. Puedes desinstalarlo: Hwalux conserva el permiso.
- **¿Tienes encendido otro servicio de accesibilidad?** Hwalux solo apaga el suyo.
- **¿Nada de eso?** [Cuéntalo aquí](../../../issues) con el modelo de tu teléfono y el nombre de la app. No incluyas datos de tu cuenta.
