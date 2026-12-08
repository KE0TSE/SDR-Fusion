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

package io.github.dsheirer.source.tuner.sdrplay;

import io.github.dsheirer.source.tuner.TunerClass;
import io.github.dsheirer.source.tuner.TunerFactory;
import io.github.dsheirer.source.tuner.manager.DiscoveredHardwareTuner;
import io.github.dsheirer.source.tuner.Tuner;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceInfo;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceType;

/**
 * Discovered SDRplay RSP tuner
 */
public abstract class DiscoveredRspTuner<R extends IControlRsp> extends DiscoveredHardwareTuner
{
    private final DeviceInfo mDeviceInfo;

    /**
     * Constructs an instance
     * @param deviceInfo to select the device from the API
     */
    protected DiscoveredRspTuner(DeviceInfo deviceInfo)
    {
        mDeviceInfo = deviceInfo;
    }

    /**
     * Information about the discovered RSP device
     * @return device info
     */
    public DeviceInfo getDeviceInfo()
    {
        return mDeviceInfo;
    }

    @Override
    public TunerClass getTunerClass()
    {
        return TunerClass.RSP;
    }

    /**
     * Type of RSP tuner device
     */
    public DeviceType getDeviceType()
    {
        return mDeviceInfo.getDeviceType();
    }

    /**
     * Constructs and starts the tuner
     */
    @Override
    public void start()
    {
        if(isIdentityBlocked())
        {
            setErrorMessage("This SDRplay identity is ambiguous or missing. VCE cannot safely select the radio.");
            return;
        }
        if(isEnabled() && !hasTuner())
        {
            try
            {
                beginRuntime();
                mTuner = createTuner();
                mTuner.start();
                tunerStarted();
            }
            catch(Exception se)
            {
                setErrorMessage("Error starting tuner [" + getId() + "]");
            }
        }
    }

    protected Tuner createTuner() throws Exception
    {
        return TunerFactory.getRspTuner(getDeviceInfo(), createRuntimeListener());
    }

    /** Paired RSPduo hardware attaches its slave bridge after the runtime has started. */
    protected void tunerStarted() { }

    @Override
    public String getId()
    {
        return persistentIdentity(getDeviceType().name() + " SER#" + getDeviceInfo().getSerialNumber());
    }

    @Override
    public String toString()
    {
        return getId();
    }
}
