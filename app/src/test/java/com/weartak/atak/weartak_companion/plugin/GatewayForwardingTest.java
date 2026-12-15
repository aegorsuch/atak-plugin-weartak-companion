package com.weartak.atak.weartak_companion.plugin;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import com.atakmap.android.maps.MapView;
import com.atakmap.coremap.cot.event.CotEvent;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class GatewayForwardingTest {
    private MultiwatchGateway gateway;
    private BleCotBridge bridge;
    private GatewayPointLedger points;
    private Object peer;
    private long now;

    @Before public void setup() throws Exception {
        Context context = mock(Context.class);
        SharedPreferences prefs = mock(SharedPreferences.class);
        SharedPreferences.Editor editor = mock(SharedPreferences.Editor.class, RETURNS_SELF);
        when(context.getSharedPreferences(anyString(), anyInt())).thenReturn(prefs);
        when(prefs.getString(anyString(), anyString())).thenAnswer(i -> i.getArgument(1));
        when(prefs.edit()).thenReturn(editor);
        when(editor.commit()).thenReturn(true);
        bridge = mock(BleCotBridge.class);
        gateway = new MultiwatchGateway(context, bridge);
        set(gateway, "main", mock(Handler.class));
        set(gateway, "token", ((GatewayPolicy) get(gateway, "policy")).start());
        MapView map = mock(MapView.class, RETURNS_DEEP_STUBS);
        when(map.getRootGroup().deepFindUID(anyString())).thenReturn(null);
        GatewayMapBridge maps = new GatewayMapBridge(map, (uid, xml) -> {}, message -> {}, prefs);
        set(gateway, "maps", maps);
        points = (GatewayPointLedger) get(maps, "points");
        peer = peer("AA:BB:CC:DD:EE:01", "watch-a");
        now = System.currentTimeMillis();
    }

    @Test public void fallbackChatPositionAndDeletionAreNotPhoneAlerts() throws Exception {
        gateway.forwardPhoneEmergency(null);
        for (String type : new String[]{null, "b-t-f", "a-f-G-U-C", "t-x-d-d", "u-d-p"}) {
            CotEvent event = mock(CotEvent.class);
            when(event.getType()).thenReturn(type);
            gateway.forwardPhoneEmergency(event);
            verify(event, never()).buildXml(any(StringBuilder.class));
        }
        assertEquals("", get(gateway, "status"));
        verifyNoInteractions(bridge);
    }

    @Test public void confirmedOwnedPointDeletionIsAlsoDispatchedToTakNetwork() throws Exception {
        own("point", "watch-a", now - 1000);
        delete("point", now);
        ArgumentCaptor<GatewayCot.Deletion> sent = ArgumentCaptor.forClass(GatewayCot.Deletion.class);
        verify(bridge).forwardPointDeletion(sent.capture());
        assertEquals("delete-point", sent.getValue().uid);
        assertEquals("point", sent.getValue().targetUid);
        assertEquals(now, sent.getValue().time);
        assertTrue(points.deleted("point"));
        assertNull(get(peer, "error"));
    }

    @Test public void validAlertsAndCancelsStillReachGatewayWatches() throws Exception {
        for (String type : new String[]{"b-a-o", "b-a-o-can"}) {
            String xml = "<event version='2.0' uid='phone-alert' type='" + type
                    + "' how='h-g-i-g-o' time='2026-10-10T12:00:00Z'"
                    + " start='2026-10-10T12:00:00Z' stale='2026-10-10T12:02:00Z'>"
                    + "<point lat='38' lon='-77' hae='0' ce='9999999' le='9999999'/>"
                    + "<detail><emergency cancel='" + type.endsWith("-can")
                    + "'>PHONE</emergency></detail></event>";
            gateway.forwardPhoneEmergency(CotEvent.parse(xml));
            java.util.List<String> sent = new java.util.ArrayList<>();
            assertTrue(((GatewayFanout) get(peer, "fanout")).drain(value -> sent.add(value)));
            assertEquals(1, sent.size());
            assertEquals(type, GatewayCot.validate(sent.get(0)).getType());
        }
        assertEquals("", get(gateway, "status"));
    }

    @Test public void unknownForeignAndStaleDeletionsNeverReachTakNetwork() throws Exception {
        delete("unknown", now);
        own("foreign", "watch-b", now - 1000);
        delete("foreign", now);
        own("newer", "watch-a", now);
        delete("newer", now - 1);
        own("edited", "watch-a", now - 1000);
        points.invalidate("edited");
        delete("edited", now);
        verifyNoInteractions(bridge);
        assertFalse(points.deleted("foreign"));
        assertFalse(points.deleted("newer"));
        assertFalse(points.deleted("edited"));
        assertFalse((Boolean) get(peer, "paused"));
    }

    @Test public void watchPositionsNeverReachNetworkDeletion() throws Exception {
        peer("AA:BB:CC:DD:EE:02", "watch-b");
        own("watch-b", "watch-a", now - 1000);
        delete("watch-b", now);
        verifyNoInteractions(bridge);
        assertFalse(points.deleted("watch-b"));
    }

    @Test public void networkFailureIsVisibleWithoutDroppingBleAndDeletionCanBeRetried() throws Exception {
        own("point", "watch-a", now - 1000);
        doThrow(new IllegalStateException("network unavailable")).doNothing()
                .when(bridge).forwardPointDeletion(any());
        delete("point", now);
        assertTrue(points.deleted("point"));
        assertTrue(((String) get(peer, "error")).contains("TAK network deletion failed"));
        assertFalse((Boolean) get(peer, "paused"));
        delete("point", now);
        verify(bridge, times(2)).forwardPointDeletion(any());
        assertNull(get(peer, "error"));
        assertFalse((Boolean) get(peer, "paused"));
    }

    private void own(String uid, String owner, long time) {
        String revision = points.begin(uid, owner, time);
        assertTrue(points.imported(uid, revision, "confirmed"));
    }

    private void delete(String uid, long time) throws Exception {
        GatewayCot.Deletion deletion = new GatewayCot.Deletion("delete-" + uid, uid, time);
        Method receive = MultiwatchGateway.class.getDeclaredMethod(
                "receiveDeletion", peer.getClass(), String.class);
        receive.setAccessible(true);
        receive.invoke(gateway, peer, GatewayCot.deletionCot(deletion));
    }

    @SuppressWarnings("unchecked")
    private Object peer(String address, String uid) throws Exception {
        Class<?> type = Class.forName(MultiwatchGateway.class.getName() + "$Peer");
        java.lang.reflect.Constructor<?> constructor =
                type.getDeclaredConstructor(WearTakBleClient.DiscoveredDevice.class);
        constructor.setAccessible(true);
        Object value = constructor.newInstance(
                new WearTakBleClient.DiscoveredDevice("watch", address, -50));
        set(value, "uid", uid);
        set(value, "negotiated", true);
        ((Map<String, Object>) get(gateway, "peers")).put(address, value);
        return value;
    }

    private static Object get(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
