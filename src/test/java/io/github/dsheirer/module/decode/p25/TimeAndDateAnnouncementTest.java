/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.module.decode.p25;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.dsheirer.bits.CorrectedBinaryMessage;
import io.github.dsheirer.module.decode.p25.phase1.Modulation;
import io.github.dsheirer.module.decode.p25.phase1.P25P1DataUnitID;
import io.github.dsheirer.module.decode.p25.phase1.P25P1NetworkConfigurationMonitor;
import io.github.dsheirer.module.decode.p25.phase1.message.tsbk.standard.osp.TimeAndDateAnnouncement;
import io.github.dsheirer.module.decode.p25.phase2.P25P2NetworkConfigurationMonitor;
import io.github.dsheirer.module.decode.p25.phase2.enumeration.DataUnitID;
import io.github.dsheirer.module.decode.p25.phase2.message.mac.MacMessage;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;

class TimeAndDateAnnouncementTest
{
    // Constructed TIME_DATE_ANN payloads, MSB first. TIA-102.AABC-E §6.2.27 and BBAD-A §3.23, Table 13.
    @Test
    void publishesYearsSince2000ForBothControlChannelFormats()
    {
        // Both valid flags, no offset, December 14, year field 26, midnight.
        check("C000C70068000000", OffsetDateTime.parse("2026-12-14T00:00Z"));
        check("C0002E8000000000", OffsetDateTime.parse("2000-02-29T00:00Z"));
        check("C000CFFFFC000000", OffsetDateTime.parse("+10191-12-31T00:00Z"));
    }

    @Test
    void validLocalTimeAtTheStartOf2000CanFallIn1999Utc()
    {
        check("E03C108000005600", OffsetDateTime.parse("2000-01-01T00:02:44+01:00"));
    }

    @Test
    void honorsOnlyTheValidSignedOffsetAndIgnoresTheReservedBit()
    {
        // July 31, 2026 at 10:15:00. The first two octets contain flags and sign-magnitude minutes.
        String dateTime = "7F806851E000";
        check("E8F0" + dateTime, OffsetDateTime.parse("2026-07-31T10:15-04:00"));
        check("F14A" + dateTime, OffsetDateTime.parse("2026-07-31T10:15+05:30"));
        check("CFFF" + dateTime, OffsetDateTime.parse("2026-07-31T10:15Z"));
        check("E439" + dateTime, null); // 1,081 minutes
    }

    @Test
    void ignoresIncompleteOrImpossibleClocks()
    {
        check("4000C70068000000", null); // date invalid
        check("8000C70068000000", null); // time invalid
        check("C000000000000000", null); // month and day unset
        check("C0002E8068000000", null); // February 29, 2026
        check("C000C70068C00000", null); // hour 24
    }

    private static void check(String payload, OffsetDateTime expected)
    {
        var tsbk = new TimeAndDateAnnouncement(P25P1DataUnitID.TRUNKING_SIGNALING_BLOCK_1,
            CorrectedBinaryMessage.loadHex("B500" + payload + "0000"), 0x293, 0L);
        // Place the MAC structure after another octet so the payload does not line up with the TSBK.
        var bits = CorrectedBinaryMessage.loadHex("000075" + payload);
        var structure = new io.github.dsheirer.module.decode.p25.phase2.message.mac.structure.TimeAndDateAnnouncement(
            bits, 16);
        var mac = new MacMessage(1, DataUnitID.UNSCRAMBLED_SACCH, bits, 0L, structure);

        assertEquals(expected, tsbk.getDateAndTime(), payload);
        assertEquals(expected, structure.getDateAndTime(), payload);
        var phase1 = new P25P1NetworkConfigurationMonitor(Modulation.C4FM).process(tsbk);
        var phase2 = new P25P2NetworkConfigurationMonitor().processMacMessage(mac);
        if(expected == null)
        {
            assertTrue(tsbk.toString().contains("INVALID DATE/TIME"));
            assertTrue(structure.toString().contains("INVALID DATE/TIME"));
            assertNull(phase1);
            assertNull(phase2);
        }
        else
        {
            long clock = expected.toInstant().toEpochMilli();
            assertEquals(clock, phase1.siteStatus().broadcastClockEpochMilliseconds());
            assertEquals(clock, phase2.siteStatus().broadcastClockEpochMilliseconds());
        }
    }
}
