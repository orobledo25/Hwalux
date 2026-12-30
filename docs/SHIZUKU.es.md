# Cómo activar Shizuku en Hwalux

[English](SHIZUKU.md) · [Volver al README](../README.es.md)

Si Shizuku ya está en ejecución, [ve directo a Hwalux](#conectar). Si solo quieres que los gestos vuelvan al salir del banco, [puedes dar ese permiso una sola vez](BANCOS.md#automatico). Para las animaciones de ventana real y los controles de un toque, Shizuku debe seguir encendido.

## Iniciar Shizuku

Si estás en la 2.0.1, ya puedes usar los controles. Las tres animaciones se incorporan en la candidata 2.0.2 con Shizuku.

Instala [Shizuku desde su sitio oficial](https://shizuku.rikka.app/). Permite que muestre la notificación de emparejamiento si vas a usar el método inalámbrico. Usa una computadora o una red de confianza. Autoriza solo apps que conozcas, porque Shizuku les permite ejecutar acciones con permisos de depuración.

### Con el teléfono, si tiene depuración inalámbrica

1. Conéctate a Wi-Fi. En Ajustes → Acerca del teléfono, toca siete veces **Número de compilación** si aún no tienes las opciones de desarrollador.
2. Abre Shizuku y toca **Emparejamiento** en la sección de depuración inalámbrica.
3. En Opciones de desarrollador, activa **Depuración inalámbrica**. Entra en esa opción y elige **Vincular dispositivo con código de vinculación**.
4. Escribe el código de seis cifras en la notificación de Shizuku sin cerrar la ventana del código. Vuelve a Shizuku y toca **Iniciar**.
5. Comprueba arriba que Shizuku está en ejecución. Si tu Huawei no muestra la opción inalámbrica, usa el cable.

### Con computadora y cable USB

1. En la computadora, descarga [Platform-Tools de Android](https://developer.android.com/tools/releases/platform-tools). Descomprime el archivo. En Windows, abre la carpeta `platform-tools`, escribe `cmd` en la barra de direcciones y pulsa Enter.
2. En el teléfono, toca siete veces **Número de compilación** en *Acerca del teléfono*. Activa **Depuración USB** en *Opciones de desarrollador*. Conecta el cable de datos y acepta la autorización para tu computadora.
3. Ejecuta `adb devices`. Continúa cuando aparezca un solo dispositivo con el estado `device`. Si pone `unauthorized`, desbloquea el teléfono y acepta el aviso de depuración.
4. En la misma ventana ejecuta **primero** esta orden:

   ```text
   adb shell
   ```

5. Ya dentro del teléfono, pega esta línea completa para Shizuku 13.6 o posterior. Si tu versión de Shizuku indica otra orden, sigue la que muestra la app.

   ```sh
   pm_path=$(pm path moe.shizuku.privileged.api) && apk_path=${pm_path#package:} && "$(dirname "$apk_path")"/lib/*/libshizuku.so
   ```

6. Escribe `exit`. Abre Shizuku en el teléfono y comprueba que está en ejecución. Ya puedes desconectar el cable.

<a id="conectar"></a>

## Conectar Hwalux

1. Abre los **ajustes de Hwalux → Sistema → Shizuku**. Si no aparece la página, comprueba que usas la edición completa de GitHub. Las ediciones de tienda omiten esta integración.
2. Toca **Estado** si falta autorización. Acepta el permiso de Shizuku para la app que estás usando. Si tienes dos copias, cada una pide su permiso. Debe decir **Conectada**.
3. Prueba una opción a la vez. Cuando el ayudante esté listo, verás **Funcionando** bajo cada animación que activaste.

### Animaciones de las apps

En un Huawei compatible, [prepara el gesto desde la barra](GESTOS.md#preparar) para probar el regreso al escritorio y los recientes. Abre **Sistema → Shizuku → Animaciones de las apps**.

| Opción | Cómo probarla |
|---|---|
| **Abrir y cerrar con la ventana real** | Abre una app desde su icono y vuelve al escritorio. La ventana de la app crece desde el icono y regresa a él. |
| **Recientes de EMUI en el dedo** | Desliza hacia arriba desde el centro de la barra y frena sin soltar. Deberían aparecer los recientes de EMUI. |
| **La app sigue viva en el dedo** | Con un vídeo en marcha, desliza hacia arriba y vuelve a bajar sin soltar. En equipos compatibles el vídeo sigue avanzando mientras mueves la ventana. |

Si una opción falla, apaga solo ese interruptor para volver a la animación habitual. La copia de pruebas puede comprobar la conexión, pero el gesto de la barra corresponde al escritorio predeterminado.

### Panel de controles e iconos

- En **Bloqueo → Avisos**, activa **Usar el panel de Hwalux** y **Controles al bajar por la derecha**. Baja desde la derecha de la cámara. Con Shizuku autorizado, toca Wi-Fi o Bluetooth para encenderlo o apagarlo. Mantén pulsado Wi-Fi para elegir una red o Bluetooth para abrir sus ajustes. Sin Shizuku, Wi-Fi abre el panel del teléfono y Bluetooth pide confirmación.
- En **Sistema → Shizuku**, elige si la cápsula oculta temporalmente iconos de avisos o del sistema y cuándo hacerlo. La hora se queda. Para ocultar iconos de forma permanente, entra en **Gestos → Barras del sistema** y sigue los pasos del permiso que se concede una vez.

## Si se apaga o se reinicia el teléfono

Después de reiniciar el teléfono, inicia Shizuku otra vez. Si ya está emparejado, prueba **Iniciar** antes de repetir el emparejamiento. Con USB, vuelve a conectar el teléfono, comprueba `adb devices` y repite los pasos 4 a 6. Si EMUI cierra Shizuku al desconectar el cable, revisa *Inicio de aplicaciones* y permite que se ejecute en segundo plano. En algunos modelos también hace falta *Permitir depuración ADB en modo Solo carga*.

Si Shizuku se detiene, Hwalux usa la animación habitual. Para retirarle el acceso a Hwalux, abre la lista de apps autorizadas de Shizuku y desmarca tu copia. Desde la **2.0.2-rc2**, al volver el servidor se reconecta el ayudante sin cerrar Ajustes. Si ves **Conectada** pero una opción sigue en **Preparándose…**, revisa la autorización en Shizuku y vuelve a **Sistema → Shizuku**. Si el teléfono indica que no la admite, deja esa opción apagada.

Cuando termines de usar Shizuku, puedes detenerlo, revocar el acceso de Hwalux en Shizuku y apagar la depuración que activaste. El permiso que hayas concedido para [reactivar el servicio de accesibilidad](BANCOS.md#automatico) se conserva por separado.
