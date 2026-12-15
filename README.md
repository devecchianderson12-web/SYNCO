# SYNCO

Controlá tu PC con Windows desde el celular Android, en la misma red Wi-Fi. App propia: diseño oscuro (o claro),
bordes redondeados y celeste con texto oscuro para que todo se lea bien.

- **`android/`** — la app del celular (Kotlin, sin librerías externas, ~130 KB).
- **`server/`** — **SYNCO Receptor** para Windows (un solo `.exe` portable, .NET Framework 4.8 que ya trae Windows).
- **`desktop/`** — **SYNCO Escritorio** para Linux (y Windows): app de Python que es **receptor y cliente**. Como cliente descubre otras PCs en la red y, con doble clic, abre su **escritorio remoto** (ventana maximizable) con control de mouse y teclado — como el celular, pero desde otra PC. Se entrega como `SYNCO-Linux.deb`.
- **`PROTOCOLO.md`** — cómo se hablan (descubrimiento, cifrado y órdenes).

## Linux (SYNCO-Linux.deb)
En Debian/Ubuntu: `sudo apt install ./SYNCO-Linux.deb` y abrí **SYNCO** desde el menú. Tiene dos pestañas:
- **Servidores:** las PCs de la red. Un clic la guarda; **doble clic** abre su escritorio remoto (se puede maximizar).
- **Este equipo:** deja que el celular o esta app controlen esta PC (nombre y PIN opcional).
Usa las herramientas del sistema (xdotool, scrot, pactl, playerctl). Funciona en X11.

## Cómo se usa
1. En la PC abrí **SYNCO-Portable.exe**. Queda en la bandeja del sistema.
   La primera vez, si Windows pregunta por el firewall, permití **redes privadas**
   (o tocá «Permitir en el firewall» en la ventana del receptor).
2. En el celular abrí **SYNCO**: encuentra la PC en la red y se conecta sola, sin PIN.
3. En **Mandos** tocá un mando. Con **+** agregás o quitás mandos por categoría; con **☰** vas a Servidores, Preferencias, Widgets, Acciones rápidas y Estado.
4. Dentro de un mando, la barra de abajo tiene teclado, mouse, multimedia, pantalla y voz; **⧉** cambia de mando.

## Funciones
**Conexión:** búsqueda automática de PCs en la red, varias PCs guardadas, IP manual, reconexión automática,
PIN + cifrado AES-256 con firma opcional (apagado por defecto), bloqueo tras 5 PIN incorrectos, encendido a distancia
(Wake on LAN y Wake on WAN).

**Mandos incluidos:**
- Esenciales: Mouse y teclado (gestos: 1 dedo mover y clic, doble toque y arrastrar, 2 dedos clic derecho, rueda y
  zoom con pellizco, 3 dedos clic del medio; botones físicos de volumen), Multimedia, Energía (apagar, reiniciar,
  suspender, hibernar, bloquear, cerrar sesión, apagar pantalla, temporizador, cancelar apagado, encender),
  Pantalla (ver la PC con zoom, elegir monitor, tocar para clic), Lupa de Windows (zoom, mover, modos, invertir),
  Volumen exacto, Teclado con Ctrl/Alt/Shift/Win.
- Sistema: Archivos (explorar y abrir), Administrador de tareas (ver, traer al frente, cerrar), Rendimiento (CPU,
  RAM, discos, tiempo encendido), Iniciar programas, Comandos, Enviar texto, Portapapeles (ida y vuelta), Windows
  (atajos), Monitor (apagar, duplicar/extender), Bandeja de CD, Color del píxel.
- Entrada: Navegación, Teclado numérico, Teclas de función, Rueda.
- Presentaciones: PowerPoint, presentaciones web, Fotos.
- Reproductores: VLC, Spotify, Reproductor de Windows, Multimedia de Windows 11, MPC-HC/BE, PotPlayer, KMPlayer,
  GOM, BSPlayer, foobar2000, Winamp, MusicBee, MediaMonkey, iTunes, J. River, Kodi, Plex, Stremio.
- Streaming web: YouTube, Netflix, Prime Video, Disney+, Max, Twitch, Crunchyroll, Hulu, SoundCloud.
- Navegadores: Chrome, Edge, Firefox, Opera, Brave.
- Programas: Zoom, Teams, Anki, Blender (teclado numérico), Juego (teclas WASD que se mantienen).
- **Mandos personalizados:** armás tus botones con combinaciones de teclas, texto, programas, comandos,
  páginas o pedidos HTTP.

**App:** favoritos, recientes, buscador, ocultar mandos, atajos en la pantalla de inicio, **widget** multimedia,
**acciones rápidas** en la barra de notificaciones (hasta 5 botones), **control por voz** en español,
**etiquetas NFC**, **Compartir → PC** (abre enlaces o escribe el texto), enlaces `synco://` e intent
`com.synco.app.ORDEN` para **Tasker** y otras automatizaciones, tema oscuro/claro/sistema, todas las opciones de
mouse (sensibilidad, rueda invertida, botones intercambiados, aceleración, limitar velocidad, pellizco,
tocar para clic), pantalla siempre encendida, vibración.

**Actualizaciones:** la app y el receptor revisan el último release `SYNCOV<n>`; si hay uno más nuevo muestran un
cartel con **Actualizar**, que descarga, reemplaza la versión vieja sin dejar copias y vuelve a abrir.

**Consumo en reposo del receptor:** 0 % de CPU (los hilos de red quedan dormidos esperando) y unos 18 MB;
la ventana solo existe mientras está abierta y la memoria se devuelve a Windows al cerrarla o al desconectarse el
celular. Revisa actualizaciones una vez al día.

## Qué no incluye (y por qué)
- Control por **Bluetooth**, mandos **infrarrojos** (IR / USB-UIRT), **TellStick**, **Android Wear** y Siri:
  necesitan hardware o plataformas aparte. Todo funciona por Wi-Fi en la red local.
- Mandos de programas solo para Mac/Linux o ya discontinuados (iPhoto, Keynote, Boxee, Picasa, XBMC viejo, etc.).

## Compilar
Lo hace GitHub solo con `.github/workflows/build.yml` en cada push a `main` y publica el release `SYNCOV<n>` con
`SYNCO.apk`, `SYNCO.exe`, `SYNCO-Portable.exe` y `SYNCO-Linux.deb`.
- La firma de la app (`android/firma/synco.jks`) va incluida para que cada versión se instale encima de la anterior.
- En la PC, a mano: `powershell -ExecutionPolicy Bypass -File server\build.ps1`.
