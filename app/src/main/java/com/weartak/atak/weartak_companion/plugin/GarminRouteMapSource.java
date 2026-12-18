package com.weartak.atak.weartak_companion.plugin;

import android.os.Handler;
import android.os.Looper;

import com.atakmap.android.importexport.CotEventFactory;
import com.atakmap.android.maps.MapEvent;
import com.atakmap.android.maps.MapEventDispatcher;
import com.atakmap.android.maps.MapItem;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.PointMapItem;
import com.atakmap.android.maps.Shape;
import com.atakmap.coremap.cot.event.CotEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Observes ATAK route CoT items and publishes normalized, bounded Garmin route records. */
final class GarminRouteMapSource implements GarminRouteForwarder.Source {
    private static final String[] ROUTE_METADATA = {
            "serverId", "serverUID", "serverUid", "routeName", "missionName", "senderUid"
    };
    private final MapView map;
    private final Set<MapItem> observed = new HashSet<>();
    private final Map<String, GarminRouteProtocol.Route> routes = new LinkedHashMap<>();
    private Consumer<GarminRouteProtocol.Route> changed;
    private Consumer<String> removed;
    private Consumer<String> rejected;
    private Runnable refreshed;
    private Consumer<String> routeRemoved;
    private boolean observeRefreshEvents;
    private final GarminRouteSourceCache<MapItem> sourceCache = new GarminRouteSourceCache<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final RouteCallbackDispatcher<MapItem> callbacks = new RouteCallbackDispatcher<>(
            runnable -> {
                if (!main.post(runnable)) throw new IllegalStateException("Main looper unavailable");
            },
            (item, removed) -> {
                if (removed) {
                    unobserveIfObserved(item);
                    if (routeRemoved != null && item.getType() != null
                            && item.getType().startsWith("b-m-r"))
                        routeRemoved.accept(item.getUID());
                } else observe(item);
            }, this::refresh);
    private final MapEventDispatcher.MapEventDispatchListener events = this::onEvent;
    private final MapItem.OnMetadataChangedListener metadata = (item, key) -> callbacks.requestRefresh();
    private final MapItem.OnTypeChangedListener type = item -> callbacks.requestRefresh();
    private final PointMapItem.OnPointChangedListener point = item -> callbacks.requestRefresh();
    private final Shape.OnPointsChangedListener shapePoints = item -> callbacks.requestRefresh();

    GarminRouteMapSource(MapView map) { this.map = map; }

    void setRefreshed(Runnable refreshed) { this.refreshed = refreshed; }
    void setRouteRemoved(Consumer<String> routeRemoved) { this.routeRemoved = routeRemoved; }
    void setObserveRefreshEvents(boolean enabled) { observeRefreshEvents = enabled; }

    boolean containsUid(String uid) {
        if (map == null || map.getRootGroup() == null)
            throw new IllegalStateException("ATAK map unavailable");
        return map.getRootGroup().deepFindUID(uid) != null;
    }

    @Override public synchronized void subscribe(Consumer<GarminRouteProtocol.Route> changed,
            Consumer<String> removed, Consumer<String> rejected) {
        if (this.changed != null) return;
        this.changed = changed;
        this.removed = removed;
        this.rejected = rejected;
        callbacks.start();
        MapEventDispatcher dispatcher = map.getMapEventDispatcher();
        for (String event : eventTypes())
            dispatcher.addMapEventListenerToBase(event, events);
        for (MapItem item : map.getRootGroup().getItemsRecursive()) observe(item);
        refresh();
    }

    @Override public synchronized void unsubscribe() {
        if (changed == null) return;
        callbacks.stop();
        MapEventDispatcher dispatcher = map.getMapEventDispatcher();
        for (String event : eventTypes())
            dispatcher.removeMapEventListenerFromBase(event, events);
        for (MapItem item : new ArrayList<>(observed)) unobserve(item);
        changed = null;
        removed = null;
        rejected = null;
        routes.clear();
        sourceCache.clear();
    }

    @Override public synchronized List<GarminRouteProtocol.Route> snapshot() {
        return scan();
    }

    synchronized List<GarminRouteProtocol.Route> snapshotStrict() {
        if (map == null || map.getRootGroup() == null)
            throw new IllegalStateException("ATAK map unavailable");
        List<GarminRouteProtocol.Route> result = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (MapItem item : map.getRootGroup().getItemsRecursive()) {
            if (item == null || item.getType() == null || !item.getType().startsWith("b-m-r")) continue;
            GarminRouteProtocol.Route route = normalize(item);
            if (!keys.add(route.key())) throw new IllegalArgumentException("Duplicate route identity");
            result.add(route);
            if (result.size() > GarminRouteProtocol.MAX_ROUTES)
                throw new IllegalArgumentException("Route catalog exceeds 8 routes");
        }
        return result;
    }

    synchronized List<GarminRouteProtocol.Route> snapshotPartial() {
        if (map == null || map.getRootGroup() == null)
            throw new IllegalStateException("ATAK map unavailable");
        List<MapItem> items = new ArrayList<>();
        for (MapItem item : map.getRootGroup().getItemsRecursive()) {
            if (item == null || item.getType() == null || !item.getType().startsWith("b-m-r")) continue;
            items.add(item);
        }
        return PhoneRouteCatalog.partialRoutes(items, MapItem::getUID, this::normalize);
    }

    private String[] eventTypes() {
        return observeRefreshEvents
                ? new String[]{MapEvent.ITEM_ADDED, MapEvent.ITEM_IMPORTED, MapEvent.ITEM_REFRESH,
                        MapEvent.ITEM_PERSIST, MapEvent.ITEM_REMOVED}
                : new String[]{MapEvent.ITEM_ADDED, MapEvent.ITEM_IMPORTED, MapEvent.ITEM_REMOVED};
    }

    private void onEvent(MapEvent event) {
        if (event == null || event.getItem() == null) return;
        callbacks.onEvent(event.getItem(), MapEvent.ITEM_REMOVED.equals(event.getType()));
    }

    private synchronized void observe(MapItem item) {
        if (changed == null || item == null || !observed.add(item)) return;
        MetadataObservers.add(item, metadata);
        for (String key : ROUTE_METADATA) item.addOnMetadataChangedListener(key, metadata);
        item.addOnTypeChangedListener(type);
        if (item instanceof PointMapItem) ((PointMapItem) item).addOnPointChangedListener(point);
        if (item instanceof Shape) ((Shape) item).addOnPointsChangedListener(shapePoints);
    }

    private synchronized void unobserveIfObserved(MapItem item) {
        if (observed.contains(item)) unobserve(item);
    }

    private synchronized void unobserve(MapItem item) {
        if (!observed.remove(item)) return;
        MetadataObservers.remove(item, metadata);
        for (String key : ROUTE_METADATA) item.removeOnMetadataChangedListener(key, metadata);
        item.removeOnTypeChangedListener(type);
        if (item instanceof PointMapItem) ((PointMapItem) item).removeOnPointChangedListener(point);
        if (item instanceof Shape) ((Shape) item).removeOnPointsChangedListener(shapePoints);
    }

    private synchronized void refresh() {
        if (changed == null) return;
        List<GarminRouteProtocol.Route> current = scan();
        Map<String, GarminRouteProtocol.Route> next = new LinkedHashMap<>();
        for (GarminRouteProtocol.Route route : current) next.put(route.key(), route);
        for (Map.Entry<String, GarminRouteProtocol.Route> previous : routes.entrySet()) {
            if (!next.containsKey(previous.getKey()) && removed != null) removed.accept(previous.getKey());
        }
        for (GarminRouteProtocol.Route route : current) {
            GarminRouteProtocol.Route previous = routes.get(route.key());
            if (previous == null || !previous.payload().equals(route.payload())) changed.accept(route);
        }
        routes.clear();
        routes.putAll(next);
        if (refreshed != null) refreshed.run();
    }

    private List<GarminRouteProtocol.Route> scan() {
        if (map == null || map.getRootGroup() == null) return Collections.emptyList();
        List<MapItem> items = new ArrayList<>();
        for (MapItem item : map.getRootGroup().getItemsRecursive()) {
            if (item == null || item.getType() == null || !item.getType().startsWith("b-m-r")) continue;
            items.add(item);
        }
        return sourceCache.scan(items, this::normalize, message -> {
            if (rejected != null) rejected.accept(message);
            LogX.w("WTK/GarminRoute", "Omitting an invalid ATAK route");
        });
    }

    private GarminRouteProtocol.Route normalize(MapItem item) {
        CotEvent event = CotEventFactory.createCotEvent(item);
        if (event == null) throw new IllegalArgumentException("Route cannot be exported");
        StringBuilder xml = new StringBuilder();
        event.buildXml(xml);
        Map<String, String> metadata = new HashMap<>();
        put(metadata, "serverId", first(item.getMetaString("serverId", ""),
                item.getMetaString("serverUID", ""), item.getMetaString("serverUid", "")));
        put(metadata, "uid", item.getUID());
        put(metadata, "name", first(item.getMetaString("routeName", ""),
                item.getMetaString("title", ""), item.getMetaString("callsign", "")));
        put(metadata, "missionName", item.getMetaString("missionName", ""));
        put(metadata, "senderUid", item.getMetaString("senderUid", ""));
        return GarminRouteProtocol.fromCotXml(xml.toString(), metadata, item.getUID());
    }

    private static String first(String... values) {
        for (String value : values) if (value != null && !value.trim().isEmpty()) return value.trim();
        return null;
    }

    private static void put(Map<String, String> map, String key, String value) {
        if (value != null && !value.trim().isEmpty()) map.put(key, value.trim());
    }
}
