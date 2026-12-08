/*
 * *****************************************************************************
 * Copyright (C) 2014-2022 Dennis Sheirer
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

package io.github.dsheirer.source.tuner.manager;

import io.github.dsheirer.source.SourceException;
import io.github.dsheirer.source.tuner.TunerClass;
import io.github.dsheirer.source.tuner.TunerFactory;
import io.github.dsheirer.source.tuner.Tuner;
import io.github.dsheirer.source.tuner.usb.USBTunerController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A USB tuner that is discovered during the USB device traversal process that has a VID and PID that match a known
 * USB tuner type that is currently supported by the software.
 */
public class DiscoveredUSBTuner extends DiscoveredHardwareTuner
{
    private Logger mLog = LoggerFactory.getLogger(DiscoveredUSBTuner.class);
    private TunerClass mTunerClass;
    private USBTunerController mRetiredController;
    private int mDeviceAddress = -1;
    private boolean mIdentityReadComplete;

    void observeIdentity(String serial, boolean complete)
    {
        bindIdentity(getId(), TunerIdentityResolver.serial(serial));
        mIdentityReadComplete = complete;
    }
    boolean identityReadComplete() { return mIdentityReadComplete; }

    String attachmentIdentity()
    {
        return getTunerClass() + " USB Bus:" + getBus() + " Port:" + getPortAddress();
    }
    private int mBus;
    private String mPortAddress;

    /**
     * Constructs an instance
     * @param bus (USB) number
     * @param portAddress (USB)
     */
    public DiscoveredUSBTuner(TunerClass tunerClass, int bus, String portAddress)
    {
        mTunerClass = tunerClass;
        mBus = bus;
        mPortAddress = portAddress;
    }

    void setDeviceAddress(int address) { mDeviceAddress = address; }

    @Override
    boolean isSameAttachment(DiscoveredHardwareTuner candidate)
    {
        if(!(candidate instanceof DiscoveredUSBTuner other)) return false;
        return isAt(other.getBus(), other.getPortAddress()) && getTunerClass() == other.getTunerClass() &&
            mDeviceAddress == other.mDeviceAddress;
    }

    /** A new attachment at the same port reuses saved settings and the operator's current mode. */
    @Override
    void recoverAttachment(DiscoveredHardwareTuner candidate)
    {
        DiscoveredUSBTuner attached = (DiscoveredUSBTuner)candidate;
        withLifecycleLock(() -> {
            String identity = getId();
            mBus = attached.mBus;
            mPortAddress = attached.mPortAddress;
            mDeviceAddress = attached.mDeviceAddress;
            mIdentityReadComplete = attached.mIdentityReadComplete;
            bindIdentity(identity, attached.hardwareSerial());
            if(!isEnabled()) return;
            setErrorMessage("USB device reconnected");
            restart();
        });
    }

    /**
     * Indicates if this USB tuner is plugged into the specified bus and port.
     * @param bus number
     * @param port address
     * @return true if there is a match
     */
    public boolean isAt(int bus, String port)
    {
        return mBus == bus && port != null && port.equalsIgnoreCase(mPortAddress);
    }

    /**
     * Tuner class as determined from the USB VID and PID values
     */
    public TunerClass getTunerClass()
    {
        return mTunerClass;
    }

    /**
     * USB bus number
     */
    public int getBus()
    {
        return mBus;
    }

    /**
     * USB port number
     */
    public String getPortAddress()
    {
        return mPortAddress;
    }

    @Override
    public String getId()
    {
        return persistentIdentity(attachmentIdentity());
    }

    @Override
    public void start()
    {
        if(isEnabled() && !hasTuner())
        {
            try
            {
                if(!isUsbStopComplete())
                    throw new SourceException("Previous USB shutdown did not finish. Restart the receiver before retrying.");
                mRetiredController = null;
                beginRuntime();
                mTuner = createTuner();
                mTuner.start();
            }
            catch(SourceException se)
            {
                //Set error message to flag this tuner with error status and invoke stop()
                setErrorMessage(se.getMessage());
                mLog.error("Unable to start tuner [" + getTunerClass() + "] - error: " + getErrorMessage());
            }
        }
    }

    /** Creates a fresh controller only after the preceding controller has relinquished native ownership. */
    protected Tuner createTuner() throws SourceException
    {
        return TunerFactory.getUsbTuner(getTunerClass(), getPortAddress(), getBus(), createRuntimeListener());
    }

    @Override
    protected void runtimeStopped(Tuner tuner)
    {
        super.runtimeStopped(tuner);
        if(tuner.getTunerController() instanceof USBTunerController usb && !usb.isUsbShutdownComplete())
            mRetiredController = usb;
    }

    @Override
    boolean isStopComplete() { return isUsbStopComplete(); }

    boolean isUsbStopComplete()
    {
        return mRetiredController == null || mRetiredController.isUsbShutdownComplete();
    }

    @Override
    public String toString()
    {
        return "USB Tuner - " + getId();
    }
}
