## Test setup

Record the exact build tested. For the rolling release, copy the plugin version,
source commit, pipeline ID, and APK SHA-256 before starting; later pipelines
replace its APK.

| Field | Value |
| --- | --- |
| Plugin version / pipeline / source commit / SHA-256 | |
| Phone model / Android version | |
| ATAK version | |
| Watch model / firmware / WearTAK app version | |
| Pairing mode and purpose | |
| Tester / date | |

Use a test TAK server and a second ATAK device. Run emergency tests only on an
isolated test network, never an operational network. Do not attach credentials,
certificates, or sensitive locations to this issue.

## Core acceptance checklist

Check an item only after it passes. For unavailable hardware or unsupported
features, leave it unchecked and record **N/A** with the reason in the results.

- [ ] **Connect and recover:** connect, move out of Bluetooth range and return,
  then toggle phone Bluetooth off/on. Status matches the actual connection.
  Traditional BLE reconnects to the same bonded watch without changing modes.
- [ ] **Delayed Companion service:** for a previously ready bonded test watch,
  exercise A11A discovery failures and delayed service startup. Retries use
  jittered 2, 5, 10, and 20-second steps, then 54-60 seconds; intentional
  disconnect, mode change, and bond loss cancel recovery. A never-ready watch
  does not gain ongoing retries, and unrelated failures keep their normal backoff.
- [ ] **Intentional disconnect:** Disconnect stays disconnected until deliberately
  reconnected. Android/Galaxy Wearable bonds remain intact.
- [ ] **Pairing-mode changes:** switch among available BLE, Samsung Wearable, and
  Garmin modes, including during connection and settings operations. Only the
  selected transport stays active; no stale connected status or old-watch data.
- [ ] **Settings:** change callsign and supported settings, save, reconnect, and
  reopen settings. The watch applies them; a failed sync is not shown as success.
- [ ] **Watch identity details (WEARTAK-279):** in supported Samsung/Garmin panels,
  verify the five alphabetical labels match BLE and the ATAK status follows the
  panel chip. Garmin MAC/RSSI show Unavailable, not the SDK numeric identifier.
  Unknown standalone callsign shows Unavailable, never phone-managed identity.
  Check absent/disconnected and multiple Garmin watches; rows wrap and scroll.
  Gateway admitted/discovery rows show only the four watch/Bluetooth labels,
  without ATAK Callsign or a local ATAK bond suffix. Existing purpose restrictions
  remain unchanged; this does not enable Garmin Configure or non-BLE Gateway.
- [ ] **Managed/standalone:** exercise Bond Single Watch and Configure Single Watch
  on BLE/Samsung. With compatible firmware, intentional disconnect releases phone
  management. Standalone settings and certificates persist. On Traditional BLE,
  loss of the managed session releases the edit lock after the documented
  30-second grace period.
- [ ] **Live points:** create a supported ATAK marker, move/rename it, and create a
  point from the watch. Supported changes reach the paired device without
  duplicates/echo loops. Do not expect BLE reconnect to replay old map points.
- [ ] **Shared-point deletion (single-bond BLE):** delete an unchanged point exchanged
  in the current session from each device. Eligible paired copies are removed;
  unrelated/newer-edited points survive. A watch-requested, revision-authorized
  clear also dispatches a standard CoT deletion through ATAK's configured network
  outputs; verify a third device on the test TAK server removes that point.
  Ordinary local map removals do not gain an automatic network broadcast.
  A network-dispatch failure is visible without disconnecting BLE; the watch's
  deletion acknowledgement still describes the local copy, not remote receipt.
  Repeat after reconnect to confirm stale deletions do not remove points.
- [ ] **Direct/broadcast chat:** receive and reply to direct and All Chat Rooms
  messages. Recipients are correct; private replies never become broadcasts.
  Watch-send echoes do not create incoming duplicates/unread notifications on
  the phone; genuine remote messages still notify with the conversation closed.
- [ ] **Named group chat (BLE/Wear OS):** use an existing group containing the
  paired phone and two remote senders, alongside a direct conversation. The watch
  shows one group room with both senders; preset/keyboard replies reach group
  members, not outsiders. Delete/empty the group before replying: no broadcast
  fallback. Repeat after reconnect.
- [ ] **Emergency lifecycle:** on an isolated network, trigger and cancel alerts
  from phone/watch and receive a remote ATAK alert. Supported alerts/cancellations
  propagate without duplicates. Stopping tracking does not cancel an alert.
- [ ] **Bloodhound:** start/stop from both devices using an existing valid point,
  replace targets quickly, then disconnect/reconnect. Both track the intended
  target; stopping preserves the marker/alert. No old shared session is replayed.
- [ ] **Remote users/location:** move a second ATAK user and check the supported
  watch-map position/callsign updates. Repeat with unavailable phone location;
  positions must not be fabricated.
- [ ] **Lifecycle/endurance:** lock the phone, background and restart ATAK, then
  exercise chat/map updates and reconnects over 30-60 minutes. No crashes,
  duplicate relays, stale settings, or false connection status. Record unusual
  heat or battery drain.
- [ ] **Companion diagnostics (no adb):** on phone and tablet, press Log, then
  scan/connect/disconnect and relay a supported point/chat. Press Send: Finishing...
  changes back to Log and ATAK offers data-package recipients (not an Android
  share sheet). Receive/open the package and verify plugin/ATAK/device/Android
  versions, UTC export time, and BLE/dispatch events. Cancel recipient selection
  and confirm a new capture still works. Restart ATAK during capture: the file
  remains under `companion-logs`, but capture stays off until Log is pressed again.
  Exercise repeated captures and the 2 MiB cap; only the latest three files remain,
  a capped log warns the user and reports its limit/drop status. Do not send
  operational logs to unapproved recipients.

## Conditional features

- [ ] **Garmin:** test direct/broadcast chat, entity/emergency updates, and
  Bloodhound. Named groups must not fall back to broadcast. Garmin does not
  provision TAK servers/P12 or promise reliable end-to-end delivery.
- [ ] **Garmin routes (compatible watch app):** add, rename, edit, and remove an
  ATAK route; verify ordered vertices and watch refresh. Route-vertex tracking
  stays local to the watch; it does not start native ATAK Bloodhound.
- [ ] **Wear OS phone routes:** with compatible single-bond and Gateway watches,
  verify existing routes appear on connection; create, rename, and edit
  routes and check names and vertex order. Connect multiple Gateway watches,
  add a late joiner, and reconnect one while another receives edits. Invalid or
  oversized catalogs must report an error and retain omitted watch routes.
  With partial-route support negotiated, verify valid routes update despite an
  invalid route; without it, verify no partial catalog reaches the watch and
  the update-required warning appears. With `phoneRouteDeleteVersion:1` negotiated,
  delete an ATAK route, including the last route, and verify only its unchanged,
  revision-matched phone mirror from this connection disappears. Retry a failed
  write; reconnect another watch; delete/recreate the same UID before delivery.
  Omitted, invalid, offline-deleted, watch-local, locally edited, and TAK-network
  routes must remain untouched. Watch-side removal stays local; it does not
  delete the ATAK/server route. Restart ATAK with saved routes and verify watches
  receive neither destructive catalogs nor deletions during restoration.
  Watches supporting partial routes but not deletion retain upserts and show
  the deletion-update warning.
- [ ] **Multiwatch Gateway (compatible Wear OS builds):** connect multiple
  watches, relay supported traffic, disconnect/reconnect one, and switch purpose.
  Gateway stays in BLE mode, does not provision settings, and leaves each watch's
  configuration unchanged. Receive direct and All Chat Rooms messages while
  Gateway is active: chat must not produce an unsupported-alert warning, and
  genuine emergency alerts/cancellations must still relay.
- [ ] **Wear OS Red X (compatible watches):** in single-watch and Gateway modes,
  place, move, hide, and show ATAK's Red X; verify each watch reflects its
  current position and visibility without altering ordinary SPI markers.
  Reconnect a watch and add a Gateway late joiner; both must receive the current
  state. Confirm older watches still connect normally.
- [ ] **Gateway Bloodhound (compatible watches):** start, replace, update, and
  stop the native ATAK target from phone and watches. Verify every connected
  watch and a late joiner see the same confirmed state. Race commands from two
  watches, disconnect one during a command, and reconnect; stale commands or
  results must not affect a newer target. A slow peer must not block others.
  Missing native state must report failure, not publish a false inactive state.
- [ ] **Gateway point deletion:** create/update a point from a Gateway watch, then
  delete it. Its unchanged ATAK copy and other connected Gateway watch copies are
  removed without disconnecting. A separate ATAK device on the test TAK server
  receives the standard CoT deletion and removes the same point. Only a
  Gateway-owned point with an unchanged, confirmed revision may produce a network
  deletion; ordinary local map removals do not gain an automatic network
  broadcast. A network-dispatch failure must be reported without
  dropping the BLE session or hiding successful local/Gateway cleanup.
  Reconnect a watch and restart the phone plugin: deleted points must
  not reappear from queued updates or snapshots. Unknown/foreign points, watch
  positions, alerts, locally edited points and deletions older than the latest
  point revision must be rejected without disconnecting the watch. Points imported
  before Gateway ownership tracking require a new watch revision before deletion
  can be authorized. Repeat with an unsupported event type: report rejection but
  preserve connection. On an isolated test network, confirm a manual alert
  cancellation with physiology device identity relays without disconnecting.
- [ ] **Phone point deletion reconciliation (when supported):** in Traditional
  and Gateway modes, delete a previously shared point while one watch is offline;
  reconnect and restart devices and confirm each watch removes only its confirmed,
  unchanged copy. Repeat with a watch-origin shared point, a reused UID, a
  watch-side edit, and an incomplete or interrupted synchronization. Unrelated,
  newer, private, and unconfirmed points must remain; local reconciliation must
  not emit a TAK-network deletion.
- [ ] **Location diagnostics (compatible Traditional BLE watch):** enable/disable
  diagnostics, disconnect, and deny location permission. Diagnostics stop when
  disabled/disconnected, report unavailable permission/provider state, and do not
  change ATAK's location source or interfere with operational traffic.

## Results

**Overall:** PASS / FAIL / BLOCKED

**N/A items and reasons:**

**Failures:** for each failure, include steps, expected/actual behavior,
timestamp, pairing mode/purpose, and a screenshot or short recording. Attach
sanitized logs where available.

**Release blockers:** wrong-recipient chat, unintended deletion, incorrect
emergency cancellation, false connection/sync success, or crashes preventing use.
