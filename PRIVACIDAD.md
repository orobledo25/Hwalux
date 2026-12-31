# Privacidad
Hwalux Launcher funciona en tu teléfono. No tiene cuentas, anuncios, estadísticas de uso ni rastreadores, y no tenemos servidores que reciban tus datos.

## Lo único que sale del teléfono
Si el clima está activado, la app pide el pronóstico al Instituto Meteorológico de Noruega (MET Norway, api.met.no). Envía unas coordenadas redondeadas a 1 km aproximadamente y el nombre y la versión de la app. Como en cualquier conexión a internet, ese servicio ve también tu dirección IP. No se envía nada que diga quién eres. En Ajustes → Clima puedes elegir otra fuente, Open-Meteo (api.open-meteo.com): entonces es ese servicio, y no MET Norway, el que recibe lo mismo. Según sus condiciones, sus registros pueden incluir las coordenadas y se borran a los 90 días.
Puedes apagar el clima o elegir una ciudad a mano en los ajustes de Hwalux, en la página del clima. Con el clima y el aviso de versiones nuevas apagados, y sin los widgets de clima y de mapa en el escritorio, la app no se conecta a internet.
Si pones el widget de mapa, descarga el dibujo de tu zona de OpenFreeMap (tiles.openfreemap.org). Ese servicio recibe qué trozos del mapa se piden, de unos 4 km de lado, el nombre y la versión de la app y tu dirección IP; no recibe tus coordenadas. Los trozos se guardan en el teléfono para no pedirlos otra vez. Al tocar el mapa se abre tu app de mapas con la zona aproximada, y desde ahí vale la política de esa app.
Para avisarte de una versión nueva, la edición que se instala desde GitHub pregunta a esa web (api.github.com) cuál es la última, una vez al día como mucho y solo mientras usas Hwalux. GitHub recibe el nombre y la versión de la app y tu dirección IP, nada más. No descarga ni instala nada por su cuenta. Se apaga en Ajustes → General o en la bienvenida.

## Ubicación
Es opcional y solo aproximada. Se usa para el clima, para el widget de mapa y para mostrar el nombre de tu zona, que se busca en una lista de ciudades guardada dentro de la app. En el teléfono queda solo la última zona, para no tener que pedirla de nuevo.

## Notificaciones
El acceso a notificaciones es opcional y sirve para los números sobre los iconos. La app cuenta cuántos avisos tiene cada aplicación; no guarda ni envía su contenido.
Si enciendes el reloj a pantalla completa del bloqueo, también los enseña ahí, respetando lo que tu teléfono oculte en esa pantalla.
El widget de música guarda por defecto solo la última canción y su carátula reducida en un archivo privado del teléfono, junto con el artista, la app y los tiempos de reproducción. Se excluye de las copias de seguridad. Desactiva «Recordar la última canción» para borrar el archivo. El widget y la cápsula eligen la música según la app que reproduce.
Si activas los banners de cristal, Hwalux muestra los avisos importantes mientras el teléfono está desbloqueado. El texto permanece en memoria mientras se muestra. Con tu permiso, desactiva los banners del sistema y restaura el ajuste anterior cuando apagas la opción.
Si enciendes el panel de avisos (experimental), enseña el contenido de tus avisos con el teléfono desbloqueado. Se lee al abrirlo, queda solo en memoria y se olvida al cerrarlo. Si respondes desde ahí, el texto se entrega a la app del aviso, y a nadie más. Al abrirse toma una imagen de la pantalla para ponerla desenfocada detrás; no se guarda ni se envía. Para mover el brillo y fijar o soltar el giro, Android pide el permiso de modificar ajustes del sistema, que Hwalux usa solo para esas dos cosas.
Si enciendes el botón para girar, Hwalux escucha el acelerómetro mientras usas una app con el giro bloqueado, solo para saber si el teléfono está de lado. Esas lecturas no se guardan ni se envían.
La cápsula puede enseñar temporizadores, descargas y rutas. Lo lee de los avisos que esas apps mantienen fijos mientras duran; no lo guarda ni lo envía.
Si tocas Grabar en el panel de controles, Android pide tu consentimiento en cada sesión. Hwalux graba solo vídeo (sin audio ni micrófono), lo guarda en Películas/Hwalux en tu teléfono y muestra un aviso y un cronómetro en la cápsula para detenerlo; no envía nada.

## Shizuku
Es opcional. Si lo tienes y lo autorizas, Hwalux lo usa para darse una vez el permiso de ocultar iconos de la barra de estado y de encenderse solo tras abrir tu banco. También cambia con él lo que toques en el panel de controles (Wi‑Fi, Bluetooth, datos y otros) y, mientras tienes abierta la ventana de Wi‑Fi, lee qué redes hay cerca y cuáles tienes guardadas, para enseñártelas, y se conecta a la que elijas. No lee sus contraseñas, y los nombres de las redes no se guardan ni salen del teléfono.
Si eliges las animaciones de ventana real, los recientes de EMUI o mantener la app activa durante el gesto, Shizuku inicia un ayudante local que controla las transiciones de las ventanas y la tarea de la app. También puede ocultar temporalmente iconos mientras se muestra la cápsula. El ayudante recibe las órdenes de Hwalux y utiliza información de las ventanas en memoria. Puedes desactivar estas opciones en Sistema → Shizuku.
## Gestos y accesibilidad
El servicio de accesibilidad es opcional y lo enciendes tú. Sirve para dibujar el gesto de subir desde la barra, bloquear con dos toques, el reloj del bloqueo y la cápsula de música. Al deslizar toma una imagen de la app que estás usando para animarla; las de las últimas 4 apps se conservan solo en memoria, media hora como mucho, y nunca se guardan ni se envían. También ve qué pantalla está delante, para saber cuándo actuar, y nota que ha salido el teclado, para no animar una imagen con él. No lee textos ni lo que escribes.
Si enciendes el volumen con los botones laterales, que viene apagado, el servicio recibe también las teclas, porque Android no deja pedir solo esas dos. Hwalux solo mira las de volumen; cualquier otra sigue su camino sin leerse ni guardarse. Con esa opción apagada no las pide.
Si eliges apps de bancos en Ajustes → Permisos, Hwalux apaga ese servicio al abrirlas y lo enciende al volver al escritorio, con el mismo permiso que oculta iconos de la barra. Sin ese permiso solo lo apaga, y lo enciendes tú con los botones de volumen o en Accesibilidad. En esos ajustes del teléfono solo quita y repone lo suyo, nunca los servicios de otras apps. La lista de apps que eliges se queda en el teléfono.
Para dibujar los iconos de señal, el panel de controles mira si hay Wi-Fi o datos y con cuánta fuerza llegan. Eso no identifica la red ni se guarda.
El permiso de Bluetooth (dispositivos cercanos) solo se pide si tocas su botón en el panel de controles. Sirve para que el teléfono te pregunte si lo enciendes o lo apagas; Hwalux no busca dispositivos ni guarda cuáles tienes.

## Aplicaciones instaladas
La app ve qué aplicaciones se pueden abrir, porque es lo que muestra en el escritorio, y anota cuántas veces abres cada una para sugerirte las que más usas. Esa lista y ese recuento se quedan en el teléfono.

## Foto de fondo y copias de seguridad
Si eliges una foto, se guarda una copia dentro de la app y la parte que encuadras se pone también como fondo del teléfono. Las copias de seguridad son archivos que creas tú y se guardan donde tú digas. Ninguna de las dos cosas se envía a nadie. Si enciendes la profundidad del reloj del bloqueo (solo en la edición que se instala desde el archivo), la persona de la foto se recorta en el propio teléfono, sin internet; la foto tampoco sale de él.

## Calendario y notas
Ver tus eventos en el widget de calendario es opcional y pide permiso. Se leen en el teléfono para enseñarlos y no se guardan ni se envían.
Las notas que escribes en Hwalux se guardan solo en tu teléfono y no se envían a nadie. Si creas una copia de seguridad, van dentro de ese archivo, sin cifrar: guárdalo en un sitio de confianza.

## Widgets de otras aplicaciones
Los widgets que añadas pertenecen a sus aplicaciones y siguen sus propias políticas de privacidad.
El widget Foto guarda dentro de la app una copia reducida de la foto que elijas. No pide permiso para ver las demás, no entra en las copias de seguridad, no se envía y se borra al quitar el widget.
El de la Galería de Huawei funciona dentro de Hwalux y busca tus fotos con el permiso de Hwalux. Solo se pide si añades ese widget, y puedes negarte. Hwalux no mira, guarda ni envía esas fotos.

## Medida de fluidez
Si la enciendes en Ajustes → Sistema → Fluidez, Hwalux cuenta los cuadros que llegan tarde en sus propias pantallas, tres minutos como mucho. El informe lleva el modelo del teléfono, la versión de Android y de Hwalux, y esos números; no incluye tus apps ni tus avisos. Se queda en el teléfono y solo sale si tú lo copias o lo compartes, después de verlo entero.

## Borrar tus datos
Al desinstalar la app se borra todo lo que guarda, salvo las copias de seguridad que hayas creado, que puedes borrar como cualquier otro archivo. Los permisos se pueden retirar cuando quieras en los ajustes del teléfono.

## Menores
La app no recoge datos personales de nadie, tampoco de menores de edad.

## Cambios y contacto
Si algo de esto cambia, se actualizará este texto y su fecha. Para cualquier duda, abre un aviso (issue) en la página del proyecto en GitHub o, si la instalaste desde una tienda, usa el contacto de su ficha.
