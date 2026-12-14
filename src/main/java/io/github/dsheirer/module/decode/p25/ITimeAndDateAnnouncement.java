/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.module.decode.p25;

import io.github.dsheirer.bits.CorrectedBinaryMessage;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * Shared TIME_DATE_ANN payload. TIA-102.AABC-E §6.2.27, Fig. 6.2.27-1 and
 * TIA-102.BBAD-A §3.23, Fig. 66 and §4.17, Table 13.
 */
public interface ITimeAndDateAnnouncement
{
    CorrectedBinaryMessage getMessage();

    /** Bit position of the Valid Date flag after the TSBK or MAC header. */
    int getTimeAndDateOffset();

    default boolean hasValidDate()
    {
        return getMessage().get(getTimeAndDateOffset());
    }

    default boolean hasValidTime()
    {
        return getMessage().get(getTimeAndDateOffset() + 1);
    }

    default boolean hasLocalTimeOffset()
    {
        return getMessage().get(getTimeAndDateOffset() + 2);
    }

    /** Returns null for incomplete announcements or invalid calendar, time or offset fields. */
    default OffsetDateTime getDateAndTime()
    {
        if(!hasValidDate() || !hasValidTime())
        {
            return null;
        }

        CorrectedBinaryMessage message = getMessage();
        int start = getTimeAndDateOffset();
        int offsetMinutes = hasLocalTimeOffset() ? message.getInt(start + 5, start + 15) : 0;
        if(message.get(start + 4))
        {
            offsetMinutes = -offsetMinutes;
        }

        int month = message.getInt(start + 16, start + 19);
        int day = message.getInt(start + 20, start + 24);
        int year = 2000 + message.getInt(start + 25, start + 37);
        int hour = message.getInt(start + 40, start + 44);
        int minute = message.getInt(start + 45, start + 50);
        int second = message.getInt(start + 51, start + 56);

        try
        {
            return OffsetDateTime.of(year, month, day, hour, minute, second, 0,
                ZoneOffset.ofTotalSeconds(offsetMinutes * 60));
        }
        catch(DateTimeException e)
        {
            return null;
        }
    }
}
