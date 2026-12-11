# Silenciador de grupos (Android)

Oculta en WhatsApp los mensajes de las personas que elijas dentro de los grupos que compartís:
ves los tuyos y los del resto, pero no los suyos, ni aunque te mencionen.

## Cómo funciona
- **Pantalla (servicio de accesibilidad):** lee la pantalla de WhatsApp y pinta un "tapón" del color del
  fondo del chat encima de cada mensaje suyo. WhatsApp solo pone el nombre en el primer mensaje de cada
  tanda, así que la app arrastra el remitente fila a fila y recuerda los mensajes ya identificados.
  También tapa las citas de sus mensajes y su vista previa en la lista de chats.
- **Notificaciones:** si una notificación de grupo trae mensajes suyos (menciones incluidas), quita la de
  WhatsApp y pone una copia sin ellos, con los mismos botones de Responder / Marcar como leído.
  Con "Reemitir todos los grupos" + grupos de WhatsApp en silencio, un bloqueado no te hace sonar nunca.

## Compilar
Cada push a `main` compila el APK en GitHub Actions y lo publica en Releases (`latest`).
Clave de firma fija en `app/debug.keystore` para instalar encima de la versión anterior.

## Límites
- WhatsApp no avisa de nada: si cambia los ids de su interfaz, puede haber que ajustar la detección
  (modo diagnóstico + "Compartir volcado").
- Al hacer scroll rápido el tapón puede ir un pelín por detrás.
- El aviso "@" en la lista de chats y el contador de no leídos los pone WhatsApp y no se pueden quitar.
