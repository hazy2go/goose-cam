# Goose Cam protocol

One WebSocket per device at `/api/ws?role=camera|viewer`. JSON text frames, `t` is the type. Plain `ping` is answered with `pong` at the edge without waking the server.

Server → everyone
- `hello {id, cameraOnline, cameraSeen, state, viewers}` once, on connect (cameraSeen: ms when the camera was last connected, or null)
- `presence {cameraOnline, viewers:[{id,name}]}`
- `event {event}` a new activity entry

Viewer → camera (the server stamps `from` and `by`, the sender's id and name; anything the viewer put there is overwritten)
- `watch {media}` start a call; `media:false` opens only the file channel
- `answer {sdp}` · `ice {candidate}` · `leave`
- `set {patch}` change settings or the view (see State)
- `cmd {name, ...}` `record` `stop-record` `play {sound}` `stop-sound` `delete {clip}` `pause {minutes}` `resume`
- `levels {on}` ask for the live sound meter · `clips` ask for the clip list · `talk {on}`

Camera → viewer (`to` = one viewer, otherwise everyone)
- `offer {sdp}` · `ice {candidate}` · `busy`
- `state {state}` cached by the server so an offline camera still shows its last known state
- `level {v}` 0–100 · `clips {list}` · `toast {text}`
- `alert {kind, level, clip}` stored and pushed (`noise`, `battery`)
- `bye` the camera was stopped on purpose, so no offline alert

File channel (`files` data channel): viewer sends `{"get":"<clip id>"}`, the camera answers `{"id","size","mime"}`, binary chunks, then `{"done":id}`.

## Changes from the 2026-12-18 audit

- **Stable viewer id.** Viewers connect with `/api/ws?role=viewer&cid=<8-24 chars [a-z0-9]>`, a random id made once per page load / app process. The server uses `<sid prefix>-<cid>` as the viewer's `id`. A second socket with the same id replaces the first (the old one is closed with 4003 "replaced", which a viewer must treat as harmless). When a viewer socket drops, the server waits 20 s before sending `leave` to the camera, and cancels it if the same id reconnects. So a Wi-Fi/LTE handoff or a tunnel restart keeps the peer-to-peer call alive.
- **Only the paired tablet can be the camera.** An Android login with `role: "camera"` in the body makes that session the camera (and signs the previous camera session out). `role=camera` sockets from any other session are refused with 4005. Web sessions can never be the camera.
- **Call id.** Every `offer` from the camera carries `call` (a short random string, new per offer). The viewer echoes it in its `answer` and its `ice`; the camera also puts it on its own `ice`. Either side drops signalling whose `call` doesn't match the current call.
- **Talk is a lease.** While the button is held, the viewer resends `talk {on:true}` every 2 s. The camera expires a talker after 5 s without a renewal, and clears all talkers when its own server link reconnects.
- **Camera stop.** Before `bye` the camera sends a cleared `state` (not recording, nobody watching, nobody talking); the server also clears those fields in its cached state on `bye`.
- **Noise pushes are throttled on the server:** at most one noise push per 5 minutes; further noise events are still stored as events.

HTTP, for things a phone does without a live connection
- `POST /api/presence {auto}` where this phone is; the server answers `{home}` and keeps noise alerts quiet while a phone with `auto` is on the home network
- `POST /api/cmd {name, sound}` only `play` and `stop-sound`, used by the "Play soft noise" button on an alert
