package com.weartak.atak.weartak_companion.plugin;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.ChecksumException;
import com.google.zxing.FormatException;
import com.google.zxing.NotFoundException;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

final class PdlQrDecoder {
    private PdlQrDecoder() { }

    static String decode(int width, int height, int[] pixels) {
        try {
            return new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(
                    new RGBLuminanceSource(width, height, pixels)))).getText();
        } catch (NotFoundException | ChecksumException | FormatException ignored) {
            return null;
        }
    }

    static String validatedPdl(String value, long nowMillis) {
        if (value == null || value.trim().length() > 16384) {
            throw new IllegalArgumentException("Invalid QR code");
        }
        String identity = value.trim();
        DittoCommunityLicense.parse(identity, nowMillis);
        return identity;
    }
}
