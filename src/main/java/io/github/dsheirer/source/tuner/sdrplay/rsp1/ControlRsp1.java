/*
 * *****************************************************************************
 * Copyright (C) 2014-2026 Dennis Sheirer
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

package io.github.dsheirer.source.tuner.sdrplay.rsp1;

import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceInfo;
import io.github.dsheirer.sdrplay.Rsp1Device;
import io.github.dsheirer.source.tuner.sdrplay.ControlRsp;

/**
 * Control wrapper for an RSP1 Device
 */
public class ControlRsp1 extends ControlRsp<Rsp1Device> implements IControlRsp1
{

    /**
     * Constructs an instance
     * @param deviceInfo for the device
     */
    public ControlRsp1(DeviceInfo deviceInfo)
    {
        super(deviceInfo, Rsp1Device.class);
    }

    /**
     * Maximum LNA index value as determined by frequency range using the API section 5. Gain Reduction Table values.
     * @return maximum (valid) LNA index value.
     */
    @Override
    public int getMaximumLNASetting()
    {
        // RSP1 has four hardware states, unlike the newer RSP models.
        return 3;
    }
}
