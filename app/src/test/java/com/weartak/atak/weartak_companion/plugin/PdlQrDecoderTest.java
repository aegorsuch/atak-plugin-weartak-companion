package com.weartak.atak.weartak_companion.plugin;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.DeflaterOutputStream;

import static org.junit.Assert.*;

public class PdlQrDecoderTest {
    private static String identity(long expires) throws Exception {
        String json = "{\"v\":2,\"it\":\"SK\",\"a\":\"test-app\",\"s\":\"test-key\","
                + "\"t\":\"test-token\",\"e\":" + expires + "}";
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DeflaterOutputStream compressed = new DeflaterOutputStream(bytes)) {
            compressed.write(json.getBytes(StandardCharsets.UTF_8));
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.toByteArray());
    }

    private static String scan(String text, boolean rotate) throws Exception {
        BitMatrix qr = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 600, 600);
        int[] pixels = new int[600 * 600];
        for (int y = 0; y < 600; y++) {
            for (int x = 0; x < 600; x++) {
                boolean black = rotate ? qr.get(y, 599 - x) : qr.get(x, y);
                pixels[y * 600 + x] = black ? 0xff000000 : 0xffffffff;
            }
        }
        return PdlQrDecoder.decode(600, 600, pixels);
    }

    @Test public void decodesValidPdlFromQrInEitherOrientation() throws Exception {
        String identity = identity(2000);
        for (boolean rotate : new boolean[]{false, true}) {
            String scanned = PdlQrDecoder.validatedPdl(scan(identity, rotate), 1000);
            assertEquals(identity, scanned);
            assertEquals(identity, new WatchDittoPdlProtocol().begin(scanned, 1000, 0)
                    .getJSONObject("payload").getString("pdl"));
        }
    }

    @Test public void rejectsUnrelatedExpiredAndOversizedCodesWithoutExposingContents()
            throws Exception {
        for (String value : new String[]{scan("private-not-a-pdl", false),
                identity(999), new String(new char[16385]).replace('\0', 'x')}) {
            try {
                PdlQrDecoder.validatedPdl(value, 1000);
                fail("Expected invalid PDL");
            } catch (IllegalArgumentException error) {
                assertFalse(error.toString().contains(value));
            }
        }
        assertNull(PdlQrDecoder.decode(8, 8, new int[64]));
    }
}
