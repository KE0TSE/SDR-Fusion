/*
 * *****************************************************************************
 * Copyright (C) 2014-2024 Dennis Sheirer
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>
 * ****************************************************************************
 */

package io.github.dsheirer.module.decode.p25.phase2.message.mac.structure;

import io.github.dsheirer.bits.CorrectedBinaryMessage;
import io.github.dsheirer.identifier.Identifier;
import io.github.dsheirer.module.decode.p25.ITimeAndDateAnnouncement;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;

/**
 * Time and date announcement
 */
public class TimeAndDateAnnouncement extends MacStructure implements ITimeAndDateAnnouncement
{
    public TimeAndDateAnnouncement(CorrectedBinaryMessage message, int offset)
    {
        super(message, offset);
    }

    @Override
    public int getTimeAndDateOffset()
    {
        return getOffset() + OCTET_2_BIT_8;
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
        return getOpcode() + " " + (dateAndTime != null ? dateAndTime : "INVALID DATE/TIME");
    }
}
