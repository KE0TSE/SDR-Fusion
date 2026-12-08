/*
 * *****************************************************************************
 * Copyright (C) 2014-2023 Dennis Sheirer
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

package io.github.dsheirer.source.tuner.sdrplay.rspDuo;

import io.github.dsheirer.source.tuner.TunerFactory;
import io.github.dsheirer.source.tuner.Tuner;
import io.github.dsheirer.source.tuner.sdrplay.DiscoveredRspTuner;
import io.github.dsheirer.source.tuner.sdrplay.RspTuner;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceInfo;

/**
 * RSPduo Tuner 1 discovered tuner.
 *
 * When constructed with a master-slave bridge, this device will be used in master-slave mode.  If the bridge is not
 * provided as construction time, the device will be configured for single-tuner operation.
 */
public class DiscoveredRspDuoTuner1 extends DiscoveredRspTuner<IControlRspDuoTuner1>
{
    public static final String RSP_DUO_ID_PREFIX = "RSPduo Tuner ";
    private MasterSlaveBridge mMasterSlaveBridge;

    /**
     * Constructs an instance configured for a single-tuner
     * @param deviceInfo describing the tuner
     */
    public DiscoveredRspDuoTuner1(DeviceInfo deviceInfo)
    {
        super(deviceInfo);
    }

    /**
     * Constructs an instance configured as Master Tuner 1.
     * @param deviceInfo describing the tuner
     * @param bridge for synchronizing with the slaved tuner 2.
     */
    public DiscoveredRspDuoTuner1(DeviceInfo deviceInfo, MasterSlaveBridge bridge)
    {
        super(deviceInfo);
        mMasterSlaveBridge = bridge;
    }

    /**
     * Constructs and starts the tuner
     */
    @Override
    protected Tuner createTuner() throws Exception
    {
        if(mMasterSlaveBridge == null) return super.createTuner();
        RspTuner tuner = TunerFactory.getRspDuoTuner(getDeviceInfo(), createRuntimeListener(), mMasterSlaveBridge);
        if(tuner.getRspTunerController() instanceof RspDuoTuner1Controller controller)
            mMasterSlaveBridge.setMaster(controller);
        return tuner;
    }

    @Override
    public String getId()
    {
        return persistentIdentity(RSP_DUO_ID_PREFIX + "1 SER#" + getDeviceInfo().getSerialNumber());
    }

    /**
     * ID for the slave tuner device, if one is present in the system.
     * @return slave tuner ID
     */
    public String getSlaveId()
    {
        return RSP_DUO_ID_PREFIX + "2 SER#" + getDeviceInfo().getSerialNumber();
    }
}
