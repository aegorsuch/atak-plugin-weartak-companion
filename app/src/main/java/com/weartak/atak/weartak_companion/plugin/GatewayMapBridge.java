package com.weartak.atak.weartak_companion.plugin;

import android.os.Handler;
import android.os.Looper;
import android.content.SharedPreferences;
import com.atakmap.android.importexport.CotEventFactory;
import com.atakmap.android.maps.MapEvent;
import com.atakmap.android.maps.MapEventDispatcher;
import com.atakmap.android.maps.MapItem;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.Marker;
import com.atakmap.android.maps.PointMapItem;
import com.atakmap.coremap.cot.event.CotEvent;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Single ATAK map subscription. Watch-owned UIDs are never exported from ATAK back to BLE. */
final class GatewayMapBridge {
    static final String IMPORT_REVISION = "weartak.gatewayPointRevision";
    static final String IMPORT_TIMING = "weartak.gatewayPointTiming";
    private static final int LIMIT = 128;
    private final MapView map;
    private final BiConsumer<String, String> publish;
    private final Consumer<String> error;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<PointMapItem, Boolean> observed = new LinkedHashMap<>();
    private final GatewayOrigins origins;
    private final GatewayPointLedger points;
    private final SharedPreferences preferences;
    private final Map<String, PointMapItem> pending = new LinkedHashMap<>();
    private boolean running;
    private boolean flushScheduled;
    private int deferred;
    private final PointMapItem.OnPointChangedListener point = this::changed;
    private final MapItem.OnMetadataChangedListener metadata = (item, key) -> changed(item);
    private final MapEventDispatcher.MapEventDispatchListener events = this::event;
    private final Runnable flush = this::flushPending;

    GatewayMapBridge(MapView map, BiConsumer<String, String> publish, Consumer<String> error) {
        this(map, publish, error, null);
    }
    GatewayMapBridge(MapView map, BiConsumer<String, String> publish,
                     Consumer<String> error, SharedPreferences originPreferences) {
        this.map = map; this.publish = publish; this.error = error;
        preferences = originPreferences;
        origins = new GatewayOrigins(originPreferences);
        points = new GatewayPointLedger(preferences == null ? "{}"
                : preferences.getString("points_v1", "{}"));
        for (Map.Entry<String, String> entry : points.deletions().entrySet()) {
            if (!entry.getKey().equals(GatewayCot.readDeletion(entry.getValue()).targetUid))
                throw new IllegalStateException("Gateway deletion ledger target mismatch");
        }
    }
    synchronized void start() {
        running = true;
        for (String type : new String[]{MapEvent.ITEM_ADDED, MapEvent.ITEM_IMPORTED, MapEvent.ITEM_REMOVED})
            map.getMapEventDispatcher().addMapEventListenerToBase(type, events);
        for (MapItem item : map.getRootGroup().getItemsRecursive()) observe(item);
    }
    synchronized void stop() {
        running = false;
        main.removeCallbacksAndMessages(null);
        for (String type : new String[]{MapEvent.ITEM_ADDED, MapEvent.ITEM_IMPORTED, MapEvent.ITEM_REMOVED})
            map.getMapEventDispatcher().removeMapEventListenerFromBase(type, events);
        for (PointMapItem item : new ArrayList<>(observed.keySet())) detach(item);
        pending.clear(); origins.clear();
        deferred = 0;
        flushScheduled = false;
    }
    static boolean supportedType(String type) {
        return GatewayCot.supportedType(type) && !GatewayCot.isChatType(type)
                && !GatewayCot.isDeletionType(type);
    }
    static CotEvent validate(String xml) {
        CotEvent event = GatewayCot.validate(xml);
        if (!supportedType(event.getType()))
            throw new IllegalArgumentException("Unsupported gateway map/position CoT");
        return event;
    }
    synchronized boolean origin(String uid, String address) {
        if (map.getSelfMarker() != null && uid.equals(map.getSelfMarker().getUID()))
            throw new IllegalArgumentException("Watch UID conflicts with phone identity");
        origins.claim(uid, address);
        return true;
    }
    synchronized void snapshot() {
        for (MapItem item : map.getRootGroup().getItemsRecursive()) {
            if (item instanceof PointMapItem) changed(item);
        }
    }
    synchronized boolean hasOrigin(String uid) { return origins.contains(uid); }
    synchronized boolean allowsPhoneEvent(String uid) {
        return !points.deleted(uid) && origins.allowsPhoneEvent(uid);
    }
    synchronized void forgetPeer(String address) { origins.forgetPeer(address); }
    synchronized boolean isDeleted(String uid) { return points.deleted(uid); }
    synchronized Map<String, String> deletions() { return points.deletions(); }
    synchronized String deletion(String uid) {
        String xml = points.deletion(uid);
        return xml == null ? null : GatewayCot.deletionCot(GatewayCot.readDeletion(xml));
    }

    synchronized String beginPointImport(CotEvent event, String owner, String address) {
        String uid = event.getUID();
        if (!points.contains(uid) && map.getRootGroup().deepFindUID(uid) != null
                && !origins.ownedBy(uid, address))
            throw new IllegalArgumentException("Point UID already exists without Gateway ownership");
        origin(uid, address);
        String revision = points.begin(uid, owner, event.getTime().getMilliseconds());
        if (revision != null) savePoints();
        return revision;
    }

    synchronized void deletePoint(GatewayCot.Deletion deletion, String owner, String xml) {
        if (deletion.time > System.currentTimeMillis() + 300000L)
            throw new GatewayPointLedger.RejectedDeletion("Point deletion time is in the future");
        MapItem item = map.getRootGroup().deepFindUID(deletion.targetUid);
        String fingerprint = item == null ? null : pointFingerprint(item);
        if (item != null && fingerprint == null)
            throw new GatewayPointLedger.RejectedDeletion("Deletion target is not an eligible Gateway point");
        points.delete(deletion.targetUid, owner, deletion.time, fingerprint, xml);
        savePoints();
        pending.remove(deletion.targetUid);
        if (item != null && !item.removeFromGroup())
            throw new IllegalStateException("Gateway point could not be removed locally");
    }

    private void savePoints() {
        if (preferences != null && !preferences.edit().putString("points_v1", points.save()).commit())
            throw new IllegalStateException("Could not persist Gateway point ownership/deletion");
    }

    private String pointFingerprint(MapItem item) {
        if (!(item instanceof Marker) || item == map.getSelfMarker()
                || (map.getSelfMarker() != null && item.getUID().equals(map.getSelfMarker().getUID()))
                || !GatewayCot.isPointType(item.getType())
                || item.hasMetaValue("emergency") || item.hasMetaValue("nevercot")) return null;
        CotEvent event = CotEventFactory.createCotEvent(item);
        if (event == null || event.getCotPoint() == null || event.findDetail("emergency") != null)
            return null;
        String fingerprint = event.getType() + "|" + event.getHow() + "|" + event.getCotPoint()
                + "|" + (event.getDetail() == null ? "" : event.getDetail().toString())
                + "|" + item.getMetaString(ReceivedCotTiming.META, "");
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(fingerprint.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte value : digest) {
                result.append(Character.forDigit((value >> 4) & 15, 16))
                        .append(Character.forDigit(value & 15, 16));
            }
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
    private void observe(MapItem item) {
        if (!(item instanceof PointMapItem) || observed.containsKey(item)) return;
        PointMapItem p = (PointMapItem) item;
        observed.put(p, false);
        p.addOnPointChangedListener(point);
        MetadataObservers.add(p, metadata);
    }
    private void detach(PointMapItem item) {
        if (Boolean.TRUE.equals(observed.remove(item))) deferred--;
        item.removeOnPointChangedListener(point);
        MetadataObservers.remove(item, metadata);
    }
    private synchronized void event(MapEvent event) {
        if (!running || event == null) return;
        MapItem item = event.getItem();
        if (MapEvent.ITEM_REMOVED.equals(event.getType())) {
            if (item instanceof PointMapItem) detach((PointMapItem) item);
            if (item != null) pending.remove(item.getUID());
            return; // Local ATAK removals never become network deletion messages.
        }
        if (MapEvent.ITEM_IMPORTED.equals(event.getType()) && item != null
                && points.contains(item.getUID())) {
            try {
                String revision = event.getExtras() == null ? null
                        : event.getExtras().getString(IMPORT_REVISION);
                if (points.matchesRevision(item.getUID(), revision)) {
                    if (points.deleted(item.getUID())) {
                        if (!points.unchanged(item.getUID(), pointFingerprint(item)))
                            error.accept("Late Gateway point import differs from deleted revision");
                        else if (!item.removeFromGroup())
                            error.accept("Late deleted Gateway point could not be removed");
                        return;
                    }
                    String timing = event.getExtras().getString(IMPORT_TIMING);
                    if (timing == null)
                        throw new IllegalStateException("Gateway point source timing missing");
                    item.setMetaString(ReceivedCotTiming.META, timing);
                    points.imported(item.getUID(), revision, pointFingerprint(item));
                } else {
                    points.observe(item.getUID(), pointFingerprint(item));
                }
                savePoints();
            } catch (RuntimeException e) {
                points.invalidate(item.getUID());
                error.accept("Gateway point import tracking failed: " + e.getMessage());
            }
        }
        observe(item); changed(item);
    }
    private synchronized void changed(MapItem item) {
        if (!running || !eligible(item) || item.getGroup() == null) return;
        observe(item);
        PointMapItem p = (PointMapItem) item;
        if (!pending.containsKey(item.getUID()) && pending.size() >= LIMIT) {
            if (!observed.get(p)) {
                observed.put(p, true);
                if (deferred++ == 0)
                    error.accept("Gateway map update queue full (128); retrying current map state");
            }
        } else {
            if (observed.put(p, false)) deferred--;
            pending.put(item.getUID(), p);
        }
        scheduleFlush();
    }
    private boolean eligible(MapItem item) {
        return item instanceof PointMapItem && supportedType(item.getType())
                && !origins.contains(item.getUID()) && !points.deleted(item.getUID())
                && !item.hasMetaValue("nevercot");
    }
    private void scheduleFlush() {
        if (!running || flushScheduled || (pending.isEmpty() && deferred == 0)) return;
        flushScheduled = true;
        main.postDelayed(flush, 100);
    }
    private synchronized void flushPending() {
        flushScheduled = false;
        if (!running) return;
        ArrayList<PointMapItem> batch = new ArrayList<>(pending.values());
        pending.clear();
        recoverDeferred();
        for (PointMapItem item : batch) export(item);
        scheduleFlush();
    }
    private void recoverDeferred() {
        // Reuse the observer ledger's dirty bits, rotating a bounded scan for fairness.
        Map<PointMapItem, Boolean> scanned = new LinkedHashMap<>();
        Iterator<Map.Entry<PointMapItem, Boolean>> iterator = observed.entrySet().iterator();
        while (deferred > 0 && pending.size() < LIMIT && scanned.size() < LIMIT && iterator.hasNext()) {
            Map.Entry<PointMapItem, Boolean> entry = iterator.next();
            PointMapItem item = entry.getKey();
            if (entry.getValue()) {
                deferred--;
                if (item.getGroup() != null && eligible(item)) pending.put(item.getUID(), item);
            }
            scanned.put(item, false);
            iterator.remove();
        }
        observed.putAll(scanned);
    }
    private void export(PointMapItem item) {
        if (!running || item.getGroup() == null || !eligible(item)) return;
        try {
            CotEvent event = CotEventFactory.createCotEvent(item);
            if (event == null || !supportedType(event.getType())) return;
            StringBuilder xml = new StringBuilder();
            event.buildXml(xml);
            validate(xml.toString());
            publish.accept(event.getUID(), xml.toString());
        } catch (RuntimeException e) { error.accept("Map export error: " + e.getMessage()); }
    }
}
