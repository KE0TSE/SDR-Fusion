/*
 * *****************************************************************************
 * Copyright (C) 2026 Dennis Sheirer
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * ****************************************************************************
 */

package io.github.dsheirer.module.decode.p25.phase1.message.tsbk.standard.osp;

import io.github.dsheirer.bits.CorrectedBinaryMessage;
import io.github.dsheirer.identifier.Identifier;
import io.github.dsheirer.module.decode.p25.ITimeAndDateAnnouncement;
import io.github.dsheirer.module.decode.p25.phase1.P25P1DataUnitID;
import io.github.dsheirer.module.decode.p25.phase1.message.tsbk.OSPMessage;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;

/**
 * Time and date announcement carried on a Phase 1 FDMA control channel.
 */
public class TimeAndDateAnnouncement extends OSPMessage implements ITimeAndDateAnnouncement
{
    public TimeAndDateAnnouncement(P25P1DataUnitID dataUnitId, CorrectedBinaryMessage message, int nac, long timestamp)
    {
        super(dataUnitId, message, nac, timestamp);
    }

    @Override
    public int getTimeAndDateOffset()
    {
        return OCTET_2_BIT_16;
    }

    @Override
    public List<Identifier> getIdentifiers()
    {
        return Collections.emptyList();
    }

    @Override
    public String toString()
    {
        OffsetDateTime dateAndTime = getDateAndTime();
        return getMessageStub() + " " + (dateAndTime != null ? dateAndTime : "INVALID DATE/TIME");
    }
}
