# IDEAS — Directo Zfy

Ideas pendientes de decidir; ninguna está aprobada ni empezada. Al empezar una sesión, recuérdale
al usuario que este documento existe. Si aprueba una idea, pásala a `PLAN.md` o al backlog y
quítala de aquí.

## Cambios de librespot (Rust) que se pueden portar al fork

Revisado el 04-12-2026 contra `librespot-org/librespot` `dev` = `15e02e8` (07-11-2026). Ya portado:
#1722, respaldo de CDN (fork `74afb47`).

- **#1745, inicio de sesión con código de dispositivo (OAuth device authorization flow)**, commit
  `1599145`. La TV mostraría un código corto y un QR con la dirección de verificación que
  devuelva Spotify, y el móvil solo tendría que autorizar. Así se dejaría de copiar la dirección `http://127.0.0.1:5588/…` en el
  segundo QR. Antes de empezar, hay que comprobar que el `client_id` de librespot acepta ese flujo.
- **#1807, límite al tamaño de los paquetes del handshake**, commit `6212dcf`. Es una corrección de
  seguridad: un AP malicioso o roto podría pedir un búfer enorme.
- **#1665, el proxy también en la conexión dealer**, commit `4ddd330`. Solo importa si algún día se
  configura un proxy.
- Para revisar con menos prioridad: #1786 (mensajes del dealer con JSON plano, `4a00590`), #1802
  (credenciales solo en memoria, `926fbae`) y #1702 (pánico con solicitudes de descubrimiento mal
  formadas, `1995951`; en Java habría que revisar el equivalente de Zeroconf).

## App

- Caché de la biblioteca remota: las canciones guardadas tardan unos 9 s con 339 canciones.
