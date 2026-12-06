# SYNCO — protocolo (red local)

## Descubrimiento
- El celular manda por difusión UDP el texto `SYNCO?` al puerto **47920**.
- Cada PC con el servidor responde (UDP, al mismo origen) un JSON:
  `{"t":"synco","v":1,"id":"…","name":"PC-SALA","port":47921,"secure":true,"mac":["AA:BB:…"]}`

## Conexión
- TCP **47921**. Cada mensaje: 4 bytes (longitud, big-endian) + contenido.
- El servidor abre con `hello` en texto plano:
  `{"t":"hello","v":1,"id","name","auth":true|false,"salt":b64,"nonce":b64}`
- Sin PIN (`auth:false`): los mensajes siguientes van en JSON plano.
- Con PIN: `master = PBKDF2-SHA256(PIN, salt, 60000, 32)`.
  El celular responde `{"nonce":b64(16),"proof":b64(HMAC(mac,"cliente"))}`.
  - `enc = HMAC-SHA256(master, "enc" | nonceServidor | nonceCliente)`
  - `mac = HMAC-SHA256(master, "mac" | nonceServidor | nonceCliente)`
  - Cada mensaje cifrado: `IV(16) | AES-256-CBC(PKCS7) | HMAC-SHA256(mac, contador(8) | dirección(1) | IV | cifrado)`.
    El contador es implícito por dirección (0 = celular→PC, 1 = PC→celular): impide repetir o reordenar.
  - Si la prueba falla, el servidor manda `{"t":"denied"}` y corta. 5 fallas en 5 min → bloqueo 5 min.
- Tras autenticar, el servidor manda `{"t":"info",…}` (nombre, SO, MAC, monitores, versión).

## Órdenes (celular → PC), campo `a`
| a | campos | qué hace |
|---|---|---|
| `mm` | x, y | mueve el mouse (relativo) |
| `mabs` | mon, fx, fy | mueve el mouse a una posición (0–1) de un monitor |
| `mc` | b (l/r/m), n (1/2) | clic |
| `md` / `mu` | b | botón abajo / arriba (arrastrar) |
| `ms` | y, x | rueda vertical / horizontal |
| `k` | k | toca una tecla con nombre (`ENTER`, `VOLUME_UP`, `A`, `F5`…) |
| `kc` | keys[] | combinación (`["CTRL","SHIFT","ESC"]`) |
| `kd` / `ku` | k | mantiene / suelta una tecla |
| `txt` | s | escribe texto (Unicode) |
| `app` | proc[], keys[] | enfoca la ventana de ese programa y manda la combinación |
| `vol` | set / delta / mute | volumen maestro; responde `{"t":"vol","v","mute"}` |
| `vol?` | — | pide el volumen |
| `pwr` | op, s | shutdown, restart, logoff, lock, sleep, hibernate, abort, monoff, timer (s segundos) |
| `mag` | op | lupa: start, in, out, up, down, left, right, invert, full, lens, dock, exit |
| `scr` | mon, w, q | pide una imagen de pantalla → `{"t":"scr","mon","n","w","h","sw","sh","img"}` |
| `ls` | p | lista carpeta ("" = unidades) → `{"t":"ls","p","items"}` |
| `open` | p | abre un archivo/carpeta en la PC |
| `ps` | all | procesos → `{"t":"ps","items"}` |
| `kill` / `focus` | pid | cierra / trae al frente |
| `run` | cmd, args | ejecuta un programa o comando |
| `url` | u | abre una dirección en el navegador de la PC |
| `clip?` / `clip` | s | lee / escribe el portapapeles |
| `perf` | — | CPU, RAM, discos, tiempo encendido → `{"t":"perf",…}` |
| `cd` | op | abre / cierra la bandeja de CD |
| `pixel` | — | color bajo el puntero → `{"t":"pixel","hex","r","g","b","x","y"}` |
| `ping` | — | responde `{"t":"pong"}` |
