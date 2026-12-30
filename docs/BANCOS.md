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

1. [Inicia Shizuku y autoriza a Hwalux](SHIZUKU.es.md). Puedes usar depuración inalámbrica si tu teléfono la incluye, o un cable USB con una computadora.
2. Vuelve a **Ajustes de Hwalux → Sistema → Permisos → Automático, sin tocar nada**. Toca **Dar el permiso** y acepta si te lo pide.
3. Comprueba que diga **Listo**. Hwalux conserva este permiso aunque detengas o desinstales Shizuku.

Para las [animaciones con la ventana real y los controles de un toque](SHIZUKU.es.md#conectar) sí hace falta que Shizuku siga en ejecución. Si solo te interesa la pausa de los bancos y ya tienes la computadora a mano, la [opción 2](#automatico) evita instalar otra app.

<a id="a-mano"></a>

## Si tienes una versión anterior a la 2.0

Lo más fácil es [actualizar](https://github.com/orobledo25/Hwalux/releases/latest). Si no puedes, apágalo a mano: en los ajustes del teléfono entra en **Accesibilidad** → *Servicios instalados* (o *Apps instaladas*) → **Hwalux**, apágalo antes de abrir el banco y enciéndelo al terminar.

## Si sigue sin abrir

- **¿Tienes instalado Shizuku?** Algunas apps no lo aceptan, ni apagado. Puedes desinstalarlo: Hwalux conserva el permiso.
- **¿Tienes encendido otro servicio de accesibilidad?** Hwalux solo apaga el suyo.
- **¿Nada de eso?** [Cuéntalo aquí](../../../issues) con el modelo de tu teléfono y el nombre de la app. No incluyas datos de tu cuenta.
