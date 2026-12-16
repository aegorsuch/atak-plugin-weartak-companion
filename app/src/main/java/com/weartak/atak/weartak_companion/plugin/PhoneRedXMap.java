package com.weartak.atak.weartak_companion.plugin;

import com.atakmap.android.maps.MapItem;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.Marker;
import com.atakmap.coremap.maps.coords.GeoPoint;

final class PhoneRedXMap {
    private PhoneRedXMap() {}

    static boolean isRedX(MapItem item) {
        return item instanceof Marker && "Red X".equals(item.getUID())
                && "b-m-p-s-p-i".equals(item.getType())
                && "icons/select_point_icon.png".equals(item.getMetaString("iconUri", ""));
    }

    static boolean update(MapView map, PhoneRedX state) {
        if (map == null || map.getRootGroup() == null) return false;
        MapItem item = map.getRootGroup().deepFindUID("Red X");
        if (!isRedX(item) || item.getGroup() == null || !item.getVisible()
                || item.hasMetaValue("nevercot")) {
            state.update(false, 0, 0);
            return true;
        }
        GeoPoint point = ((Marker) item).getPoint();
        if (point == null) throw new IllegalArgumentException("Red X point unavailable");
        state.update(true, point.getLatitude(), point.getLongitude());
        return true;
    }
}
