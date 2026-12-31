# Cómo conseguir gestos naturales

[English](GESTURES.md) · [Volver al README](../README.es.md)

En los teléfonos Huawei, cuando el escritorio no es el de la marca, al subir desde la barra la app se encoge con bordes rectos y sin seguir al dedo. Hwalux puede dibujar ese gesto: la ventana sigue a tu dedo y aterriza en su icono.

> Este gesto es solo para **teléfonos Huawei**. En otras marcas lo dibuja el sistema, y el resto de las animaciones funciona igual.

<p align="center"><img src="es/gesture.jpg" width="260" alt="La ventana de la app sigue al dedo y vuelve a su icono"></p>

<a id="preparar"></a>

## Prepáralo

1. **Pon Hwalux como launcher predeterminado.** Ajustes de Hwalux → **Sistema → General → Elegir launcher predeterminado**. El gesto solo funciona así.
2. **Usa la navegación por gestos.** Se elige en los ajustes de navegación del sistema del teléfono. Con los tres botones, el gesto queda en pausa.
3. **Enciende el gesto.** Ajustes de Hwalux → **Gestos** → *Gesto natural desde la barra*. Te lleva a Accesibilidad, donde enciendes el servicio de Hwalux. Si el teléfono no te deja, abre la información de la app y busca *Permitir ajustes restringidos*.
4. **Que EMUI no lo cierre.** En esa misma sección, toca *Que EMUI no lo cierre* y pon Hwalux Launcher en **Gestionar manualmente**, con todo encendido. Sin esto, el gesto puede dejar de funcionar al rato.

## Para que se vea lo mejor posible

| Ajuste | Recomendado | Por qué |
|---|---|---|
| **Aspecto → Animaciones → Abrir apps** | Hwalux | La ventana crece desde el icono y vuelve a él |
| **Aspecto → Animaciones → Cargar la app al tocar** | Encendido | La app carga mientras su ventana crece y se abre antes. Necesita el servicio de Hwalux |
| **Aspecto → Animaciones → Velocidad** | Normal | El mejor equilibrio. En *Suave* se nota más cualquier salto |
| **Gestos → Barras del sistema → Ocultar la barra en el escritorio** | Encendido | La barra solo se ve dentro de las apps |
| **Sistema → General → Ahorro de batería** | Apagado | Con él encendido, la luz se queda quieta |
| Teléfono: frecuencia de la pantalla | La más alta | A 120 Hz el movimiento sigue más de cerca al dedo |
| Teléfono: ahorro de energía | Apagado | Puede bajar la frecuencia de la pantalla |

Si has quitado las animaciones en los ajustes de accesibilidad o de desarrollador del teléfono, Hwalux también se salta algunos efectos.

## Cómo moverte

| Para… | Haz esto |
|---|---|
| Ir al escritorio | Sube desde la barra y suelta. La ventana vuelve a su icono |
| Ver las apps recientes | Sube y detente sin levantar el dedo |
| Pasar a la app anterior | Desliza de lado sobre la barra |
| Arrepentirte | Vuelve a bajar el dedo antes de soltar |

Sube desde el centro de la barra. En EMUI, las esquinas de abajo son del asistente.

## Animaciones opcionales con Shizuku

Una vez que el gesto normal funcione, [inicia Shizuku y autoriza a Hwalux](SHIZUKU.es.md). En **Ajustes de Hwalux → Sistema → Shizuku → Animaciones de las apps**, prueba primero *Abrir y cerrar con la ventana real*. Abre una app desde el escritorio y desliza hacia arriba para volver a su icono.

Si quieres ver los recientes al frenar o que un vídeo siga avanzando durante el gesto, activa esas opciones por separado. [Aquí puedes probar las tres y recuperar la animación habitual](SHIZUKU.es.md#conectar).

## Si algo no se ve bien

| Qué ves | Qué probar |
|---|---|
| Bordes rectos, o la ventana no sigue al dedo | El servicio está apagado. Repite el paso 3: algunos teléfonos lo apagan al reiniciar o al actualizar |
| Funciona y al rato deja de hacerlo | Revisa el paso 4 |
| La ventana se desvanece en vez de llegar a un icono | Esa app no tiene icono en la página que estás viendo. Ponla en el escritorio o dentro de una carpeta |
| La barra se ve blanca | **Gestos → Barras del sistema → Barra de navegación** → *Translúcida* |
| Sigue sin ir fluido | [Abre un aviso](../../../issues) con el modelo del teléfono, la versión del sistema y la app en la que pasa |

## ¿Y mi privacidad?

Para dibujar el gesto, Hwalux toma una imagen de la app solo cuando deslizas desde la barra. Las de las últimas 4 apps se conservan en memoria, media hora como mucho, para enseñarlas al cambiar entre ellas. Nunca se guardan ni se envían. Más en [Privacidad](../PRIVACIDAD.md).
