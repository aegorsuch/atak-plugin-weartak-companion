package com.weartak.atak.weartak_companion.plugin;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Manually admitted, independently negotiated, bounded per-watch CoT gateway. */
final class MultiwatchGateway {
    private static final String TAG = "WTK/Gateway";
    private final Context context;
    private final BleCotBridge bridge;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final GatewayPolicy policy = new GatewayPolicy();
    private final BondFailureTracker bondFailures = new BondFailureTracker();
    private final SharedPreferences prefs;
    private final Map<String, Peer> peers = new LinkedHashMap<>();
    private final Map<String, WearTakBleClient.DiscoveredDevice> discoveries = new LinkedHashMap<>();
    private final LinkedHashSet<String> chatOrigins = new LinkedHashSet<>();
    private WearTakBleClient scanner;
    private GatewayMapBridge maps;
    private com.atakmap.android.maps.MapView mapView;
    private final PhoneRedX redX = new PhoneRedX();
    private boolean redXPositionError;
    private PhoneRouteCatalogRelay phoneRoutes;
    private BloodhoundBridge gatewayBloodhoundBridge;
    private GatewayBloodhound bloodhound;
    private LinearLayout panel;
    private long token, scanGeneration;
    private boolean scanning;
    private long nextBloodhoundRefresh;
    private String status = "";
    private final Runnable pump = new Runnable() {
        @Override public void run() {
            if (!policy.current(token)) return;
            boolean redXValid = false;
            for (Peer peer : peers.values()) {
                if (peer.negotiated && peer.redXEnabled) {
                    redXValid = updateRedX();
                    break;
                }
            }
            if (bloodhound != null) {
                try {
                    GatewayBloodhound.Completed done = bloodhound.poll(SystemClock.elapsedRealtime());
                    if (done != null) {
                        for (Peer peer : peers.values()) {
                            if (peer.bloodhoundState == done.peer && peer.negotiated
                                    && done.session.equals(peer.protocolSession) && current(peer)) {
                                peer.bloodhoundResults.addLast(done.result);
                                break;
                            }
                        }
                    }
                } catch (org.json.JSONException e) {
                    error("Bloodhound result serialization failed: " + e.getMessage());
                }
            }
            if (SystemClock.elapsedRealtime() >= nextBloodhoundRefresh) {
                nextBloodhoundRefresh = SystemClock.elapsedRealtime() + 2000;
                refreshBloodhound();
            }
            for (Peer peer : peers.values()) {
                if (!current(peer) || !peer.negotiated || peer.client == null
                        || !peer.client.gatewayTxIdle()) continue;
                if (peer.redXEnabled && redXValid) {
                    try {
                        long now = SystemClock.elapsedRealtime();
                        String state = redX.pending(peer.redXState, peer.protocolSession, now);
                        if (state != null) {
                            if (peer.client.writeJsonLineToWatch(state, peer.bleSession)) {
                                redX.accepted(peer.redXState, now);
                                if ("Red X output blocked; retrying".equals(peer.error))
                                    peer.error = null;
                                continue;
                            }
                            peer.error = "Red X output blocked; retrying";
                        }
                    } catch (org.json.JSONException e) {
                        peer.error = "Red X serialization failed: " + e.getMessage();
                        LogX.e(TAG, peer.error, e);
                    }
                }
                if (peer.bloodhoundEnabled && bloodhound != null) {
                    if (!peer.bloodhoundResults.isEmpty()) {
                        if (peer.client.writeJsonLineToWatch(peer.bloodhoundResults.peekFirst(),
                                peer.bleSession)) peer.bloodhoundResults.removeFirst();
                        continue;
                    }
                    if (bloodhound.needsState(peer.bloodhoundState)) {
                        try {
                            if (peer.client.writeJsonLineToWatch(
                                    bloodhound.state(peer.protocolSession).toString(), peer.bleSession))
                                bloodhound.stateAccepted(peer.bloodhoundState);
                        } catch (org.json.JSONException | IllegalStateException e) {
                            peer.error = "Bloodhound state not sent: " + e.getMessage();
                            LogX.w(TAG, peer.error);
                        }
                        continue;
                    }
                }
                queueDeletions(peer);
                boolean accepted = peer.fanout.drain(xml -> sendMap(peer, xml));
                if (!accepted) peer.error = "Map output blocked; retrying paced handoff";
            }
            main.postDelayed(this, 250);
        }
    };

    private static final class Peer {
        final WearTakBleClient.DiscoveredDevice device;
        WearTakBleClient client;
        long session = -1;
        long forwarded;
        String uid, callsign;
        String status = "NOT CONNECTED";
        String error;
        BlePairingRecovery pairingRecovery;
        boolean paused;
        boolean negotiated;
        boolean bloodhoundEnabled;
        boolean redXEnabled;
        PhoneRedX.Peer redXState = new PhoneRedX.Peer();
        GatewayBloodhound.Peer bloodhoundState = new GatewayBloodhound.Peer();
        final java.util.ArrayDeque<String> bloodhoundResults = new java.util.ArrayDeque<>();
        String protocolSession;
        long bleSession = -1;
        Runnable negotiationTimeout;
        final GatewayFanout fanout = new GatewayFanout();
        final GatewayNegotiation negotiation = new GatewayNegotiation();
        final LinkedHashSet<String> pendingDeletions = new LinkedHashSet<>();
        final Map<String, String> received = new LinkedHashMap<String, String>(512, 0.75f, true);
        String team, role;
        long delivered;
        Peer(WearTakBleClient.DiscoveredDevice device) { this.device = device; }
    }

    MultiwatchGateway(Context context, BleCotBridge bridge) {
        this.context = context;
        this.bridge = bridge;
        prefs = PluginPrefs.get(context, "wtk_gateway_v1");
    }

    void start() {
        token = policy.start();
        phoneRoutes = new PhoneRouteCatalogRelay(com.atakmap.android.maps.MapView.getMapView());
        phoneRoutes.start();
        com.atakmap.android.maps.MapView view = com.atakmap.android.maps.MapView.getMapView();
        mapView = view;
        gatewayBloodhoundBridge = new BloodhoundBridge(view, new BloodhoundBridge.Transport() {
            @Override public boolean connected() { return policy.current(token); }
            @Override public boolean send(JSONObject envelope) { return false; }
        }, false, (uid, tracking) -> {
            if (!tracking && bloodhound != null) bloodhound.nativeStopped(uid);
            refreshBloodhound();
        });
        bloodhound = new GatewayBloodhound(new GatewayBloodhound.Native() {
            @Override public JSONObject snapshot() throws Exception { return gatewayBloodhoundBridge.nativeSnapshot(); }
            @Override public void start(JSONObject target) throws Exception { gatewayBloodhoundBridge.start(target); }
            @Override public void stop(String uid) throws Exception { gatewayBloodhoundBridge.stop(uid); }
            @Override public void update(JSONObject target) throws Exception { gatewayBloodhoundBridge.update(target); }
        });
        refreshBloodhound();
        maps = new GatewayMapBridge(com.atakmap.android.maps.MapView.getMapView(),
                (uid, xml) -> fanout(uid, xml, null), this::error, prefs);
        maps.start();
        bridge.startGatewayChatForwarding(bundle -> onMain(() -> forwardPhoneChat(bundle)));
        main.postDelayed(pump, 250);
        scanner = new WearTakBleClient(context, null, "scanner");
        scanner.start();
        for (String address : new LinkedHashSet<>(prefs.getStringSet("admitted", new LinkedHashSet<>()))) {
            if (peers.size() >= GatewayPolicy.CAP) break;
            Peer peer = new Peer(new WearTakBleClient.DiscoveredDevice(
                    prefs.getString("name_" + address, null), address, 0));
            peer.uid = prefs.getString("uid_" + address, null);
            peer.callsign = prefs.getString("callsign_" + address, null);
            peer.team = prefs.getString("team_" + address, null);
            peer.role = prefs.getString("role_" + address, null);
            peers.put(address, peer);
            String ready = new AutoReconnectPreference(
                    PluginPrefs.get(context, GatewayPolicy.retryPreferences(address))).armedAddress();
            if (address.equals(ready)) activate(peer, false);
            else peer.paused = true;
        }
        render();
    }

    private void rememberChatOrigin(String origin) {
        chatOrigins.add(origin);
        while (chatOrigins.size() > 512)
            chatOrigins.remove(chatOrigins.iterator().next());
    }

    private void forwardPhoneChat(android.os.Bundle bundle) {
        if (!policy.current(token) || maps == null) return;
        try {
            GatewayCot.ChatRoute chat = GatewayCot.buildChat(bundle);
            String origin = chat.senderUid + "|" + chat.messageId;
            if (maps.hasOrigin(chat.uid) || chatOrigins.contains(origin)) return;
            rememberChatOrigin(origin);
            fanoutChat(chat, null);
        } catch (RuntimeException e) {
            error("Chat not forwarded: " + e.getMessage());
        }
    }

    private void fanoutChat(GatewayCot.ChatRoute chat, Peer source) {
        for (Peer peer : peers.values()) {
            if (peer == source || !peer.negotiated) continue;
            if (GatewayCot.chatAllowsRecipient(chat, peer.uid)) {
                if (!peer.fanout.offer(chat.uid, chat.xml)) {
                    peer.error = "Chat output queue full (128); message not queued";
                    LogX.w(TAG, peer.device.address + ": " + peer.error);
                }
            }
        }
        render();
    }

    void stop() {
        policy.stop();
        if (phoneRoutes != null) phoneRoutes.stop();
        phoneRoutes = null;
        mapView = null;
        if (gatewayBloodhoundBridge != null) gatewayBloodhoundBridge.close();
        gatewayBloodhoundBridge = null;
        bloodhound = null;
        bridge.stopGatewayChatForwarding();
        if (maps != null) maps.stop();
        maps = null;
        ++scanGeneration;
        scanning = false;
        if (scanner != null) scanner.stop();
        scanner = null;
        for (Peer peer : peers.values()) stopPeer(peer);
        peers.clear();
        discoveries.clear();
        chatOrigins.clear();
        main.removeCallbacksAndMessages(null);
        panel = null;
    }

    void bind(LinearLayout panel) { this.panel = panel; render(); }

    void forwardPhoneEmergency(com.atakmap.coremap.cot.event.CotEvent event) {
        if (!policy.current(token) || maps == null || event == null
                || !PhoneEmergencyRelay.isEmergencyType(event.getType())) return;
        try {
            StringBuilder xml = new StringBuilder();
            event.buildXml(xml);
            GatewayCot.validate(xml.toString());
            if (!maps.allowsPhoneEvent(event.getUID())) return;
            fanout(event.getUID(), xml.toString(), null);
        } catch (RuntimeException e) {
            error("Alert not forwarded: " + e.getMessage());
        }
    }

    private void saveAdmissions() {
        SharedPreferences.Editor editor = prefs.edit().putStringSet("admitted",
                new LinkedHashSet<>(peers.keySet()));
        for (Peer peer : peers.values()) editor.putString("name_" + peer.device.address, peer.device.name);
        editor.apply();
    }

    private boolean current(Peer peer) {
        return policy.current(token, peer.device.address, peer.session)
                && peers.get(peer.device.address) == peer;
    }

    private void activate(Peer peer, boolean manual) {
        peer.session = policy.admit(peer.device.address, manual, !manual);
        if (peer.session < 0) { error("Watch admission rejected"); return; }
        peer.paused = false;
        peer.status = manual ? "Connecting…" : "Reconnecting bonded peer…";
        final long owner = token;
        final long session = peer.session;
        WearTakBleClient client = new WearTakBleClient(context, null, peer.device.address, bondFailures);
        peer.client = client;
        client.setStatusListener(connected -> onMain(() -> {
            if (!policy.current(owner, peer.device.address, session) || !current(peer)) return;
            peer.status = connected ? "CONNECTED" : "NOT CONNECTED";
            if (!connected) {
                if (phoneRoutes != null) phoneRoutes.disconnected(peer.device.address);
                if (bloodhound != null) bloodhound.disconnected(peer.bloodhoundState);
                peer.bloodhoundEnabled = false;
                peer.redXEnabled = false;
                peer.redXState = new PhoneRedX.Peer();
                peer.bloodhoundState = new GatewayBloodhound.Peer();
                peer.bloodhoundResults.clear();
                peer.negotiated = false;
                peer.negotiation.clear();
                peer.protocolSession = null;
                peer.bleSession = -1;
                peer.fanout.clear();
                peer.pendingDeletions.clear();
                peer.received.clear();
                if (peer.negotiationTimeout != null) main.removeCallbacks(peer.negotiationTimeout);
            } else peer.status = "Waiting for watch startup…";
            render();
        }));
        client.setJsonListener(new WearTakBleClient.JsonListener() {
            private boolean valid() {
                return policy.current(owner, peer.device.address, session) && current(peer)
                        && peer.client == client;
            }
            private void beginGateway(JSONObject info, long receiveSession) {
                String handshake = java.util.UUID.randomUUID().toString();
                if (!peer.negotiation.beginWhenWatchReady(info, handshake, receiveSession,
                        SystemClock.elapsedRealtime())) return;
                peer.status = "Negotiating…";
                peer.error = null;
                peer.protocolSession = handshake;
                client.setGatewayHealthSession(handshake);
                if (peer.negotiationTimeout != null) main.removeCallbacks(peer.negotiationTimeout);
                peer.negotiationTimeout = () -> {
                    if (!valid() || !handshake.equals(peer.protocolSession)
                            || !peer.negotiation.timedOut(receiveSession, SystemClock.elapsedRealtime())) return;
                    if (!client.retryGatewayHandshake(receiveSession)) return;
                    peer.error = "Gateway handshake timed out (10s); retrying bonded watch.";
                    LogX.w(TAG, peer.error);
                    render();
                };
                main.postDelayed(peer.negotiationTimeout, GatewayNegotiation.TIMEOUT_MS);
                try {
                    String hello = GatewayPolicy.hello(handshake);
                    if (!client.writeJsonLineToWatch(hello, receiveSession))
                        peer.error = "Gateway handshake could not be queued";
                } catch (org.json.JSONException e) {
                    peer.error = "Gateway handshake failed: " + e.getMessage();
                    LogX.e(TAG, peer.error, e);
                }
                render();
            }
            @Override public void onReady() { onMain(() -> {
                if (!valid()) return;
                final long bleSession = client.getReadySession();
                if (bleSession < 0) return;
                peer.status = "Waiting for watch startup…";
                peer.error = null;
                peer.pairingRecovery = null;
                peer.negotiated = false;
                peer.protocolSession = null;
                peer.bleSession = bleSession;
                client.setGatewayHealthSession(null);
                peer.negotiation.waitForWatchInfo(bleSession, SystemClock.elapsedRealtime());
                if (peer.negotiationTimeout != null) main.removeCallbacks(peer.negotiationTimeout);
                peer.negotiationTimeout = () -> {
                    if (!valid() || !peer.negotiation.waitingForWatchInfo(bleSession)
                            || !peer.negotiation.timedOut(bleSession, SystemClock.elapsedRealtime())) return;
                    if (!client.retryGatewayHandshake(bleSession)) return;
                    peer.error = "Watch startup timed out (10s); retrying bonded watch.";
                    LogX.w(TAG, peer.error);
                    render();
                };
                main.postDelayed(peer.negotiationTimeout, GatewayNegotiation.TIMEOUT_MS);
                // Request again in case the initial notification preceded the CCCD callback.
                if (!client.writeJsonLineToWatch("{\"msg_type\":\"request_watch_info\"}", bleSession)) {
                    peer.error = "Watch startup request could not be queued";
                    LogX.w(TAG, peer.error);
                }
                render();
            }); }
            @Override public void onJson(String json) {
                final long receiveSession = client.getReadySession();
                onMain(() -> {
                    if (!valid() || receiveSession < 0 || receiveSession != client.getReadySession()) return;
                    try {
                        JSONObject env = new JSONObject(json);
                        String type = env.optString("msgType");
                        if ("watch_info".equals(type)) {
                            beginGateway(env, receiveSession);
                        } else if ("gateway_ready".equals(type)) {
                            if (!peer.negotiation.acknowledge(env, receiveSession, SystemClock.elapsedRealtime()))
                                throw new IllegalArgumentException("Unsupported/stale gateway acknowledgement");
                            String uid = env.getString("uid");
                            if (uid.trim().isEmpty()) throw new IllegalArgumentException("Watch identity missing");
                            for (Peer other : peers.values()) {
                                if (other != peer && uid.equals(other.uid))
                                    throw new IllegalArgumentException("Duplicate watch UID");
                            }
                            maps.origin(uid, peer.device.address);
                            peer.uid = uid;
                            peer.callsign = env.getString("callsign");
                            peer.team = env.optString("team", "");
                            peer.role = env.optString("role", "");
                            client.confirmGatewayHandshake(receiveSession);
                            prefs.edit().putString("uid_" + peer.device.address, peer.uid)
                                    .putString("callsign_" + peer.device.address, peer.callsign)
                                    .putString("team_" + peer.device.address, peer.team)
                                    .putString("role_" + peer.device.address, peer.role).apply();
                            if (!peer.negotiated) {
                                peer.redXEnabled = env.optInt("phoneRedXVersion", 0) == 1;
                                peer.redXState = new PhoneRedX.Peer();
                                peer.bloodhoundEnabled = env.optInt("gatewayBloodhoundVersion", 0) == 1;
                                peer.bloodhoundState = new GatewayBloodhound.Peer();
                                peer.bloodhoundResults.clear();
                                if (peer.bloodhoundEnabled) refreshBloodhound();
                            }
                            peer.negotiated = true;
                            if (phoneRoutes != null) {
                                if (env.optInt("phoneRouteVersion", 0) == 1)
                                    phoneRoutes.ready(peer.device.address, client, receiveSession,
                                            peer.protocolSession, PhoneRouteCatalog.supportsPartial(env),
                                            PhoneRouteCatalog.supportsDeletion(env));
                                else phoneRoutes.disconnected(peer.device.address);
                            }
                            peer.status = "CONNECTED";
                            main.removeCallbacks(peer.negotiationTimeout);
                            peer.pendingDeletions.addAll(maps.deletions().keySet());
                            queueDeletions(peer);
                            for (Peer other : peers.values()) {
                                if (other == peer || !other.negotiated) continue;
                                for (Map.Entry<String, String> previous : other.received.entrySet()) {
                                    if (!maps.isDeleted(previous.getKey())
                                            && GatewayReplay.allows(previous.getValue(), peer.uid,
                                            System.currentTimeMillis())
                                            && !peer.fanout.offer(previous.getKey(), previous.getValue()))
                                        peer.error = "Map snapshot queue full (128)";
                                }
                            }
                            maps.snapshot();
                        } else if ("gateway_bloodhound_command".equals(type)) {
                            if (bloodhound == null
                                    || !peer.negotiation.accepts(env.optString("session"), receiveSession)
                                    || !GatewayBloodhound.accepts(env, peer.protocolSession,
                                            peer.bloodhoundEnabled)
                                    || json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 4096)
                                throw new IllegalArgumentException("Unnegotiated/stale Bloodhound command");
                            if (peer.bloodhoundResults.size() >= 31)
                                throw new IllegalStateException("Bloodhound result queue full");
                            String result = bloodhound.command(peer.bloodhoundState,
                                    peer.protocolSession, env, SystemClock.elapsedRealtime());
                            if (result != null) peer.bloodhoundResults.addLast(result);
                        } else if ("gateway_error".equals(type)) {
                            if (peer.protocolSession != null && peer.protocolSession.equals(env.optString("session")))
                                throw new IllegalStateException(env.optString("error", "Watch rejected gateway data"));
                        } else if ("gateway_cot".equals(type)) {
                            if (!peer.negotiation.accepts(env.getString("session"), receiveSession))
                                throw new IllegalArgumentException("Unnegotiated/stale gateway data");
                            String cot = env.getString("cot");
                            com.atakmap.coremap.cot.event.CotEvent event;
                            try {
                                event = GatewayCot.validate(cot);
                            } catch (GatewayCot.UnsupportedTypeException e) {
                                peer.error = "Gateway event not forwarded: " + e.getMessage();
                                LogX.w(TAG, peer.device.address + ": " + peer.error);
                                render();
                                return;
                            }
                            if (GatewayCot.isDeletionType(event.getType())) {
                                receiveDeletion(peer, cot);
                                render();
                                return;
                            }
                            GatewayCot.validatePeer(cot, peer.uid);
                            GatewayCot.ChatRoute chat = GatewayCot.isChatType(event.getType())
                                    ? GatewayCot.readChat(cot) : null;
                            if (chat == null && !GatewayCot.isPointType(event.getType()))
                                maps.origin(event.getUID(), peer.device.address);
                            String previous = peer.received.get(event.getUID());
                            if (cot.equals(previous)) return;
                            if (previous != null && GatewayCot.isChatType(event.getType()))
                                throw new IllegalArgumentException("Conflicting duplicate chat message");
                            if (previous != null && event.getTime().getMilliseconds()
                                    < GatewayCot.validate(previous).getTime().getMilliseconds()) return;
                            String pointRevision = null;
                            if (GatewayCot.isPointType(event.getType())) {
                                pointRevision = maps.beginPointImport(event, peer.uid, peer.device.address);
                                if (pointRevision == null) {
                                    if (maps.isDeleted(event.getUID())) {
                                        peer.error = "Point update rejected: point was deleted";
                                        LogX.w(TAG, peer.device.address + ": " + peer.error);
                                        render();
                                    }
                                    return;
                                }
                            }
                            if (chat != null) rememberChatOrigin(chat.senderUid + "|" + chat.messageId);
                            bridge.forwardGatewayCot(cot, pointRevision);
                            peer.received.put(event.getUID(), cot);
                            while (peer.received.size() > 512)
                                peer.received.remove(peer.received.keySet().iterator().next());
                            if (chat == null) fanout(event.getUID(), cot, peer);
                            else fanoutChat(chat, peer);
                            ++peer.forwarded;
                        }
                    } catch (Exception e) {
                        String message = "Gateway protocol error: " + e.getMessage();
                        LogX.e(TAG, peer.device.address + " watch forward failed", e);
                        pause(peer);
                        peer.error = message;
                    }
                    render();
                });
            }
            @Override public void onPaired(String uid, String callsign) { }
            @Override public void onPairingRecoveryChanged(BlePairingRecovery recovery) { onMain(() -> {
                if (!valid()) return;
                peer.pairingRecovery = recovery;
                render();
            }); }
            @Override public void onError(String message) { onMain(() -> {
                if (!valid()) return;
                peer.error = "BLE error: " + message;
                LogX.w(TAG, peer.device.address + ": " + message);
                render();
            }); }
            @Override public void onTrustLost(String address, String reason) { onMain(() -> {
                if (!valid()) return;
                pause(peer);
                peer.error = peer.pairingRecovery == null
                        ? "Trust lost: " + reason + ". Connect again to pair." : null;
                LogX.w(TAG, peer.device.address + ": Trust lost: " + reason);
                render();
            }); }
        });
        client.setAutomaticReconnectAllowed(true);
        client.start();
        if (manual) client.connectToSelectedDevice(peer.device);
    }

    private void stopPeer(Peer peer) {
        if (phoneRoutes != null) phoneRoutes.disconnected(peer.device.address);
        if (bloodhound != null) bloodhound.disconnected(peer.bloodhoundState);
        if (peer.negotiationTimeout != null) main.removeCallbacks(peer.negotiationTimeout);
        peer.negotiated = false;
        peer.redXEnabled = false;
        peer.redXState = new PhoneRedX.Peer();
        peer.negotiation.clear();
        peer.protocolSession = null;
        peer.bleSession = -1;
        peer.fanout.clear();
        peer.pendingDeletions.clear();
        if (peer.client == null) return;
        peer.client.setGatewayHealthSession(null);
        peer.client.setJsonListener(null);
        peer.client.setStatusListener(null);
        peer.client.stop();
        peer.client = null;
    }

    private void pause(Peer peer) {
        policy.remove(peer.device.address);
        peer.session = -1;
        if (peer.client != null) peer.client.disconnect();
        stopPeer(peer);
        peer.paused = true;
        peer.status = "NOT CONNECTED / paused";
    }

    private void remove(Peer peer) {
        pause(peer);
        peers.remove(peer.device.address);
        if (maps != null) maps.forgetPeer(peer.device.address);
        prefs.edit().remove("name_" + peer.device.address)
                .remove("uid_" + peer.device.address).remove("callsign_" + peer.device.address)
                .remove("team_" + peer.device.address).remove("role_" + peer.device.address).apply();
        PluginPrefs.get(context, GatewayPolicy.retryPreferences(peer.device.address)).edit().clear().apply();
        saveAdmissions();
        render();
    }

    private void scan() {
        if (scanner == null || scanning) return;
        discoveries.clear();
        scanning = true;
        status = "";
        final long owner = token, scan = ++scanGeneration;
        render();
        scanner.scanForDevices(new WearTakBleClient.ScanListener() {
            private boolean valid() { return policy.current(owner) && scan == scanGeneration; }
            @Override public void onDeviceFound(WearTakBleClient.DiscoveredDevice device) {
                onMain(() -> {
                    if (!valid()) return;
                    discoveries.put(device.address, device);
                    render();
                });
            }
            @Override public void onDevicesExpired(List<String> addresses) {
                onMain(() -> {
                    if (!valid()) return;
                    for (String address : addresses) discoveries.remove(address);
                    render();
                });
            }
            @Override public void onScanFinished(List<WearTakBleClient.DiscoveredDevice> devices) {
                onMain(() -> {
                    if (!valid()) return;
                    discoveries.clear();
                    for (WearTakBleClient.DiscoveredDevice device : devices)
                        discoveries.put(device.address, device);
                    scanning = false;
                    status = discoveries.isEmpty() ? "No WearTAK watches found. Open WearTAK on the watch."
                            : "";
                    render();
                });
            }
            @Override public void onScanError(String message) { onMain(() -> {
                if (!valid()) return;
                scanning = false;
                error("Scan error: " + message);
            }); }
        });
    }

    private void select(WearTakBleClient.DiscoveredDevice device) {
        if (peers.containsKey(device.address)) return;
        if (peers.size() >= GatewayPolicy.CAP) { error("Nine-watch admission limit reached. Remove a watch first."); return; }
        if (!discoveries.containsKey(device.address)) { error("Scan and select this watch again."); return; }
        Peer peer = new Peer(device);
        peers.put(device.address, peer);
        activate(peer, true);
        saveAdmissions();
        render();
    }

    private void error(String message) { status = message; LogX.w(TAG, message); render(); }
    private void refreshBloodhound() {
        if (bloodhound == null) return;
        try {
            bloodhound.refresh();
        } catch (Exception e) {
            String message = "Native Bloodhound state unavailable: " + e.getMessage();
            if (!message.equals(status)) error(message);
        }
    }
    private void receiveDeletion(Peer source, String cot) {
        GatewayCot.Deletion deletion = GatewayCot.readDeletion(cot);
        try {
            for (Peer peer : peers.values()) {
                if (deletion.targetUid.equals(peer.uid))
                    throw new GatewayPointLedger.RejectedDeletion("Watch positions cannot be deleted");
            }
            String xml = GatewayCot.deletionCot(deletion);
            maps.deletePoint(deletion, source.uid, xml);
            for (Peer peer : peers.values()) {
                peer.received.remove(deletion.targetUid);
                if (peer.negotiated) {
                    peer.pendingDeletions.add(deletion.targetUid);
                    queueDeletions(peer);
                }
            }
            ++source.forwarded;
            source.error = null;
            try {
                bridge.forwardPointDeletion(deletion);
                LogX.i(TAG, source.device.address
                        + ": owned point deleted locally; Gateway copies queued; TAK network deletion dispatched");
            } catch (RuntimeException e) {
                source.error = "Point cleared locally; TAK network deletion failed: " + e.getMessage();
                LogX.e(TAG, source.device.address + ": " + source.error, e);
            }
        } catch (GatewayPointLedger.RejectedDeletion e) {
            source.error = "Point deletion rejected: " + e.getMessage();
            LogX.w(TAG, source.device.address + ": " + source.error);
        }
    }

    private void queueDeletions(Peer peer) {
        java.util.Iterator<String> iterator = peer.pendingDeletions.iterator();
        while (iterator.hasNext()) {
            String uid = iterator.next();
            String xml = maps.deletion(uid);
            if (xml != null && !peer.fanout.offer(uid, xml)) break;
            iterator.remove();
        }
    }

    private void fanout(String uid, String xml, Peer source) {
        if (maps != null && maps.isDeleted(uid)) return;
        for (Peer peer : peers.values()) {
            if (peer == source || !peer.negotiated || uid.equals(peer.uid)) continue;
            if (source == null && peer.redXEnabled && isLocalRedX(uid)) continue;
            if (!peer.fanout.offer(uid, xml)) {
                peer.error = "Map output queue full (128); latest new entity not queued";
                LogX.w(TAG, peer.device.address + ": " + peer.error);
            }
        }
        render();
    }

    private boolean isLocalRedX(String uid) {
        if (!"Red X".equals(uid) || mapView == null || mapView.getRootGroup() == null) return false;
        return PhoneRedXMap.isRedX(mapView.getRootGroup().deepFindUID(uid));
    }

    private boolean updateRedX() {
        try {
            boolean available = PhoneRedXMap.update(mapView, redX);
            redXPositionError = false;
            return available;
        } catch (IllegalArgumentException e) {
            if (!redXPositionError)
                error("Red X position unavailable; retaining previous watch state");
            redXPositionError = true;
            return false;
        }
    }
    private boolean sendMap(Peer peer, String xml) {
        if (!peer.negotiated || peer.bleSession != peer.client.getReadySession()) return false;
        try {
            GatewayCot.ReplayEvent event = GatewayCot.readReplayEvent(xml);
            if (!GatewayCot.isDeletionType(event.type) && maps.isDeleted(event.uid)) return true;
            String envelope = new JSONObject().put("msg_type", "gateway_cot")
                    .put("session", peer.protocolSession).put("cot", xml).toString();
            if (!peer.client.writeJsonLineToWatch(envelope, peer.bleSession)) return false;
            ++peer.delivered;
            render();
            return true;
        } catch (org.json.JSONException e) {
            peer.error = "Map envelope failed: " + e.getMessage();
            LogX.e(TAG, peer.error, e);
            return false;
        }
    }
    private void onMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) action.run(); else main.post(action);
    }
    private void text(LinearLayout root, String value) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(13);
        view.setTextColor(android.graphics.Color.WHITE);
        view.setPadding(dp(4), dp(4), dp(4), dp(4));
        root.addView(view);
    }
    private Button button(LinearLayout root, String label, Runnable action) {
        Button view = new Button(context);
        view.setText(label);
        view.setTextSize(12);
        view.setAllCaps(false);
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setMinHeight(dp(48));
        view.setPadding(dp(8), dp(4), dp(8), dp(4));
        view.setBackgroundResource(R.drawable.btn_gray);
        view.setTextColor(android.graphics.Color.WHITE);
        view.setOnClickListener(v -> action.run());
        root.addView(view);
        return view;
    }
    private int dp(int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
    private void render() {
        if (panel == null) return;
        panel.removeAllViews();
        if (!status.isEmpty()) text(panel, status);
        button(panel, scanning ? "Scanning…" : "Scan", this::scan).setEnabled(!scanning);
        List<Peer> orderedPeers = new ArrayList<>(peers.values());
        orderedPeers.sort((left, right) -> Boolean.compare(right.negotiated, left.negotiated));
        for (Peer peer : orderedPeers) {
            WearTakBleClient.DiscoveredDevice latest = discoveries.get(peer.device.address);
            if (latest == null) latest = peer.device;
            WearTakBleClient.DiscoveredDevice identity = peer.client != null
                    ? peer.client.withSessionIdentity(latest) : latest;
            if (scanner != null) identity = scanner.withSessionIdentity(identity);
            String watch = identity.standaloneCallsign;
            if (watch == null || watch.trim().isEmpty()) watch = identity.advertisedCallsign;
            if (watch == null || watch.trim().isEmpty()) watch = peer.callsign;
            text(panel, BleDeviceAdapter.identityLines(context.getResources(), null, null,
                    identity.address, identity.rssi, watch, identity.productName, true)
                    + "\n"
                    + (peer.callsign == null ? "" : peer.callsign + " • " + peer.uid
                    + (peer.team == null || peer.team.isEmpty() ? "" : " • " + peer.team)
                    + (peer.role == null || peer.role.isEmpty() ? "" : " / " + peer.role) + "\n")
                    + peer.forwarded + " received • " + peer.delivered + " queued to watch"
                    + (peer.error == null ? "" : "\n" + peer.error));
            TextView badge = new TextView(context);
            badge.setText(peer.paused ? "NOT CONNECTED" : peer.status);
            badge.setGravity(android.view.Gravity.CENTER_VERTICAL);
            badge.setTextSize(12);
            badge.setPadding(dp(8), dp(4), dp(8), dp(4));
            badge.setMinHeight(dp(32));
            badge.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            WearTakPlugin.styleConnectionStatus(badge);
            panel.addView(badge);
            if (peer.pairingRecovery != null) {
                LinearLayout recovery = new LinearLayout(context);
                recovery.setOrientation(LinearLayout.VERTICAL);
                panel.addView(recovery);
                peer.pairingRecovery.show(recovery, () -> {
                    bondFailures.clear(WearTakBleClient.pairingIdentity(peer.device));
                    peer.pairingRecovery = null;
                    peer.error = null;
                    pause(peer);
                    activate(peer, true);
                    render();
                });
            }
            LinearLayout actions = new LinearLayout(context);
            actions.setGravity(android.view.Gravity.CENTER_VERTICAL);
            panel.addView(actions);
            Button connect = button(actions, peer.paused ? "Connect" : "Disconnect", () -> {
                if (peer.paused) activate(peer, true); else pause(peer);
                render();
            });
            connect.setEnabled(peer.pairingRecovery == null);
            LinearLayout.LayoutParams connectSize = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
            connectSize.setMargins(0, 0, dp(8), 0);
            connect.setLayoutParams(connectSize);
            button(actions, "Remove", () -> remove(peer))
                    .setLayoutParams(new LinearLayout.LayoutParams(
                            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        }
        for (WearTakBleClient.DiscoveredDevice device : discoveries.values()) {
            if (peers.containsKey(device.address)) continue;
            text(panel, BleDeviceAdapter.identityLines(context.getResources(),
                    scanner == null ? device : scanner.withSessionIdentity(device),
                    null, null, true));
            button(panel, "Connect", () -> select(device))
                    .setEnabled(peers.size() < GatewayPolicy.CAP);
        }
    }
}
