package com.example.freeclipsound;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HuaweiBoxToneTest {

    @Test public void parsesTlvFields() {
        byte[] data = HuaweiBoxTone.concat(HuaweiBoxTone.hex("2bb4"), HuaweiBoxTone.fieldBytes(2, new byte[]{1, 2, 3}));
        assertArrayEquals(new byte[]{1, 2, 3}, HuaweiBoxTone.field(data, 2));
        assertEquals(null, HuaweiBoxTone.field(data, 9));
        assertEquals(0x2bb4, HuaweiBoxTone.intBe16(HuaweiBoxTone.hex("2bb4")));
    }

    @Test public void crcMatchesXmodem() {
        assertEquals(0x31c3, HuaweiBoxTone.crc16("123456789".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test public void matchesBoxToneCatalog() {
        String[][] models = {
            {"华为 FreeClip 2 典藏版", "BTFT0027", "FreeClip 2"},
            {"HUAWEI FreeBuds 6 悦彰耳机", "BTFT0020", "FreeBuds 6"},
            {"FreeBudsPro5 马年典藏款", "BTFT0023", "FreeBuds Pro 5"},
            {"freebuds-7", "btft0028", "FreeBuds 7"}
        };
        for (String[] row : models) {
            assertEquals(row[2], HuaweiBoxTone.modelLabel(row[0]));
            assertEquals(row[2], HuaweiBoxTone.modelLabel(row[1]));
        }
        for (String name : new String[]{null,"HUAWEI WATCH","FreeClip","FreeBuds 6i","FreeBuds 7i",
                "FreeBuds 6 i","FreeBuds Pro 50","BTFT00270","HUAWEI FreeBuds Pro 4"}) {
            assertFalse(name, HuaweiBoxTone.looksSupported(name));
        }
    }

    @Test public void identifiesSupportedEarphoneFamilies() {
        assertEquals("freeclip2", HuaweiBoxTone.familyOf("FreeClip 2 左"));
        assertEquals("freeclip2", HuaweiBoxTone.familyOf("BTFT0027"));
        assertEquals("freeclip", HuaweiBoxTone.familyOf("HUAWEI FreeClip"));
        assertEquals("huawei", HuaweiBoxTone.familyOf("HUAWEI FreeBuds 5"));
        assertEquals("other", HuaweiBoxTone.familyOf("SoundCore 3"));
        assertEquals("unknown", HuaweiBoxTone.familyOf(null));
        assertTrue(HuaweiBoxTone.looksSupported("FreeClip 2"));
        assertFalse(HuaweiBoxTone.looksSupported("我的音箱"));
    }

    @Test public void buildsTonePackageHeader() throws Exception {
        byte[] pcm = new byte[320];
        byte[] mcu = new byte[]{1, 2, 3, 4};
        byte[] pack = HuaweiBoxTone.tonePackage(pcm, "Whistle", mcu);
        int bodyLength = HuaweiBoxTone.intBe(Arrays.copyOf(pack, 4));
        assertEquals(pack.length - 4 - 32 - 4, bodyLength);
        assertEquals(4 + 32 + bodyLength + 4, pack.length);
        assertEquals(16700, readLe32(pack, 36 + 12));
        assertEquals("Whistle", new String(Arrays.copyOfRange(pack, 36 + 16, 36 + 16 + 7), StandardCharsets.US_ASCII));

        byte[] desc = new byte[10];
        desc[0] = (byte) (15470 & 255);
        desc[1] = (byte) (15470 >>> 8);
        desc[3] = 0x10;
        desc[5] = 1;
        desc[6] = 20;
        byte[] nameField = new byte[32];
        System.arraycopy("Whistle".getBytes(StandardCharsets.US_ASCII), 0, nameField, 0, 7);
        int expectedCrc = HuaweiBoxTone.crc16(HuaweiBoxTone.concat(desc, nameField));
        assertEquals(expectedCrc, (pack[36] & 255) | ((pack[37] & 255) << 8));
    }

    private static int readLe32(byte[] data, int offset) {
        return (data[offset] & 255) | ((data[offset + 1] & 255) << 8)
                | ((data[offset + 2] & 255) << 16) | ((data[offset + 3] & 255) << 24);
    }
}
