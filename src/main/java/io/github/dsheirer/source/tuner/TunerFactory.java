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

package io.github.dsheirer.source.tuner;

import io.github.dsheirer.preference.source.RspDuoSelectionMode;
import io.github.dsheirer.source.SourceException;
import io.github.dsheirer.source.tuner.airspy.AirspyTuner;
import io.github.dsheirer.source.tuner.airspy.AirspyTunerConfiguration;
import io.github.dsheirer.source.tuner.airspy.AirspyTunerController;
import io.github.dsheirer.source.tuner.airspy.hf.AirspyHfTuner;
import io.github.dsheirer.source.tuner.airspy.hf.AirspyHfTunerConfiguration;
import io.github.dsheirer.source.tuner.airspy.hf.AirspyHfTunerController;
import io.github.dsheirer.source.tuner.configuration.TunerConfiguration;
import io.github.dsheirer.source.tuner.hackrf.HackRFTuner;
import io.github.dsheirer.source.tuner.hackrf.HackRFTunerConfiguration;
import io.github.dsheirer.source.tuner.hackrf.HackRFTunerController;
import io.github.dsheirer.source.tuner.hydrasdr.HydraSdrTuner;
import io.github.dsheirer.source.tuner.hydrasdr.HydraSdrTunerConfiguration;
import io.github.dsheirer.source.tuner.hydrasdr.HydraSdrTunerController;
import io.github.dsheirer.source.tuner.recording.RecordingTunerConfiguration;
import io.github.dsheirer.source.tuner.rtl.EmbeddedTuner;
import io.github.dsheirer.source.tuner.rtl.RTL2832Tuner;
import io.github.dsheirer.source.tuner.rtl.RTL2832TunerController;
import io.github.dsheirer.source.tuner.rtl.e4k.E4KEmbeddedTuner;
import io.github.dsheirer.source.tuner.rtl.e4k.E4KTunerConfiguration;
import io.github.dsheirer.source.tuner.rtl.fc0013.FC0013EmbeddedTuner;
import io.github.dsheirer.source.tuner.rtl.fc0013.FC0013TunerConfiguration;
import io.github.dsheirer.source.tuner.rtl.r8x.r820t.R820TEmbeddedTuner;
import io.github.dsheirer.source.tuner.rtl.r8x.r820t.R820TTunerConfiguration;
import io.github.dsheirer.source.tuner.rtl.r8x.r828d.R828DEmbeddedTuner;
import io.github.dsheirer.source.tuner.rtl.r8x.r828d.R828DTunerConfiguration;
import io.github.dsheirer.source.tuner.sdrplay.DiscoveredRspTuner;
import io.github.dsheirer.source.tuner.sdrplay.RspTuner;
import io.github.dsheirer.source.tuner.sdrplay.DeviceSelectionMode;
import io.github.dsheirer.source.tuner.sdrplay.RspException;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceInfo;
import io.github.dsheirer.source.tuner.sdrplay.api.device.DeviceType;
import io.github.dsheirer.source.tuner.sdrplay.api.device.RspDuoMode;
import io.github.dsheirer.source.tuner.sdrplay.api.device.TunerSelect;
import io.github.dsheirer.source.tuner.sdrplay.rsp1.ControlRsp1;
import io.github.dsheirer.source.tuner.sdrplay.rsp1.DiscoveredRsp1Tuner;
import io.github.dsheirer.source.tuner.sdrplay.rsp1.IControlRsp1;
import io.github.dsheirer.source.tuner.sdrplay.rsp1.Rsp1TunerConfiguration;
import io.github.dsheirer.source.tuner.sdrplay.rsp1.Rsp1TunerController;
import io.github.dsheirer.source.tuner.sdrplay.rsp1a.ControlRsp1a;
import io.github.dsheirer.source.tuner.sdrplay.rsp1a.DiscoveredRsp1aTuner;
import io.github.dsheirer.source.tuner.sdrplay.rsp1a.IControlRsp1a;
import io.github.dsheirer.source.tuner.sdrplay.rsp1a.Rsp1aTunerConfiguration;
import io.github.dsheirer.source.tuner.sdrplay.rsp1a.Rsp1aTunerController;
import io.github.dsheirer.source.tuner.sdrplay.rsp1b.ControlRsp1b;
import io.github.dsheirer.source.tuner.sdrplay.rsp1b.DiscoveredRsp1bTuner;
import io.github.dsheirer.source.tuner.sdrplay.rsp1b.IControlRsp1b;
import io.github.dsheirer.source.tuner.sdrplay.rsp1b.Rsp1bTunerConfiguration;
import io.github.dsheirer.source.tuner.sdrplay.rsp1b.Rsp1bTunerController;
import io.github.dsheirer.source.tuner.sdrplay.rsp2.ControlRsp2;
import io.github.dsheirer.source.tuner.sdrplay.rsp2.DiscoveredRsp2Tuner;
import io.github.dsheirer.source.tuner.sdrplay.rsp2.IControlRsp2;
import io.github.dsheirer.source.tuner.sdrplay.rsp2.Rsp2TunerConfiguration;
import io.github.dsheirer.source.tuner.sdrplay.rsp2.Rsp2TunerController;
import io.github.dsheirer.source.tuner.sdrplay.rspDuo.ControlRspDuoTuner1Master;
import io.github.dsheirer.source.tuner.sdrplay.rspDuo.ControlRspDuoTuner1Single;
import io.github.dsheirer.source.tuner.sdrplay.rspDuo.ControlRspDuoTuner2Single;
import io.github.dsheirer.source.tuner.sdrplay.rspDuo.ControlRspDuoTuner2Slave;
import io.github.dsheirer.source.tuner.sdrplay.rspDuo.DiscoveredRspDuoTuner1;
import io.github.dsheirer.source.tuner.sdrplay.rspDuo.DiscoveredRspDuoTuner2;
import io.github.dsheirer.source.tuner.sdrplay.rspDuo.IControlRspDuoTuner1;
import io.github.dsheirer.source.tuner.sdrplay.rspDuo.IControlRspDuoTuner2;
import io.github.dsheirer.source.tuner.sdrplay.rspDuo.MasterSlaveBridge;
import io.github.dsheirer.source.tuner.sdrplay.rspDuo.RspDuoTuner1Configuration;
import io.github.dsheirer.source.tuner.sdrplay.rspDuo.RspDuoTuner1Controller;
import io.github.dsheirer.source.tuner.sdrplay.rspDuo.RspDuoTuner2Configuration;
import io.github.dsheirer.source.tuner.sdrplay.rspDuo.RspDuoTuner2Controller;
import io.github.dsheirer.source.tuner.sdrplay.rspDx.ControlRspDx;
import io.github.dsheirer.source.tuner.sdrplay.rspDx.DiscoveredRspDxTuner;
import io.github.dsheirer.source.tuner.sdrplay.rspDx.IControlRspDx;
import io.github.dsheirer.source.tuner.sdrplay.rspDx.RspDxTunerConfiguration;
import io.github.dsheirer.source.tuner.sdrplay.rspDx.RspDxTunerController;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Factory for creating tuners and tuner configurations
 */
public class TunerFactory
{
    private static final Logger mLog = LoggerFactory.getLogger(TunerFactory.class);

    private TunerFactory()
    {
    }

    /**
     * Creates one or two (e.g. RSPduo) Discovered RSP tuner instances for the RSP device.
     * @param deviceInfo describing the RSP device
     * @param selectionMode to specify how to configure an RSPduo dual-tuner device.
     * @return zero or more discovered RSP tuners.
     */
    public static List<DiscoveredRspTuner> getRspTuners(DeviceInfo deviceInfo, RspDuoSelectionMode selectionMode)
    {
        List<DiscoveredRspTuner> tuners = new ArrayList<>();

        switch(deviceInfo.getDeviceType())
        {
            case RSP1:
                tuners.add(new DiscoveredRsp1Tuner(deviceInfo));
                break;
            case RSP1A:
                tuners.add(new DiscoveredRsp1aTuner(deviceInfo));
                break;
            case RSP1B:
                tuners.add(new DiscoveredRsp1bTuner(deviceInfo));
                break;
            case RSP2:
                tuners.add(new DiscoveredRsp2Tuner(deviceInfo));
                break;
            case RSPdx:
            case RSPdxR2:
                tuners.add(new DiscoveredRspDxTuner(deviceInfo));
                break;
            case RSPduo:
                switch(selectionMode)
                {
                    case SINGLE_1:
                        if((deviceInfo.getAvailableRspDuoModeMask() & RspDuoMode.SINGLE_TUNER.getValue()) != 0 &&
                            (deviceInfo.getAvailableTuners().getValue() & TunerSelect.TUNER_1.getValue()) != 0)
                        {
                            deviceInfo.setDeviceSelectionMode(DeviceSelectionMode.SINGLE_TUNER_1);
                            tuners.add(new DiscoveredRspDuoTuner1(deviceInfo));
                        }
                        break;
                    case SINGLE_2:
                        if((deviceInfo.getAvailableRspDuoModeMask() & RspDuoMode.SINGLE_TUNER.getValue()) != 0 &&
                            (deviceInfo.getAvailableTuners().getValue() & TunerSelect.TUNER_2.getValue()) != 0)
                        {
                            deviceInfo.setDeviceSelectionMode(DeviceSelectionMode.SINGLE_TUNER_2);
                            tuners.add(new DiscoveredRspDuoTuner2(deviceInfo));
                        }
                        break;
                    case DUAL:
                        MasterSlaveBridge bridge = new MasterSlaveBridge();
                        if((deviceInfo.getAvailableRspDuoModeMask() & RspDuoMode.MASTER.getValue()) != 0)
                        {
                            deviceInfo.setDeviceSelectionMode(DeviceSelectionMode.MASTER_TUNER_1);
                            tuners.add(new DiscoveredRspDuoTuner1(deviceInfo, bridge));

                            //The second tuner becomes available after the master is selected.
                            DeviceInfo deviceInfoTuner2 = deviceInfo.copy();
                            deviceInfoTuner2.setDeviceSelectionMode(DeviceSelectionMode.SLAVE_TUNER_2);
                            tuners.add(new DiscoveredRspDuoTuner2(deviceInfoTuner2, bridge));
                        }
                        else if((deviceInfo.getAvailableRspDuoModeMask() & RspDuoMode.SLAVE.getValue()) != 0)
                        {
                            deviceInfo.setDeviceSelectionMode(DeviceSelectionMode.SLAVE_TUNER_2);
                            tuners.add(new DiscoveredRspDuoTuner2(deviceInfo, bridge));
                        }
                        break;
                }
                break;
            default:
                mLog.warn("SDRPlay API returned an unknown tuner type [" + deviceInfo.getDeviceType() +
                        "] with serial number [" + deviceInfo.getSerialNumber() + "]");
        }

        return tuners;
    }

    /**
     * Locates the matching RSP device described by the device info object and creates an RSP tuner instance.
     * @param deviceInfo to match
     * @param tunerErrorListener to monitor the tuner's status
     * @return constructed RSP tuner instance
     * @throws RspException if the device is not available or is not supported
     */
    public static RspTuner getRspTuner(DeviceInfo info, ITunerErrorListener listener) throws RspException
    {
        return createRspTuner(info, listener, null);
    }

    public static RspTuner getRspDuoTuner(DeviceInfo info, ITunerErrorListener listener,
                                         MasterSlaveBridge bridge) throws RspException
    {
        return createRspTuner(info, listener, bridge);
    }

    private static RspTuner createRspTuner(DeviceInfo info, ITunerErrorListener listener,
                                          MasterSlaveBridge bridge) throws RspException
    {
        io.github.dsheirer.source.tuner.sdrplay.RspTunerController<?> controller = switch(info.getDeviceType())
        {
            case RSP1 -> new Rsp1TunerController(new ControlRsp1(info), listener);
            case RSP1A -> new Rsp1aTunerController(new ControlRsp1a(info), listener);
            case RSP1B -> new Rsp1bTunerController(new ControlRsp1b(info), listener);
            case RSP2 -> new Rsp2TunerController(new ControlRsp2(info), listener);
            case RSPdx, RSPdxR2 -> new RspDxTunerController(new ControlRspDx(info), listener);
            case RSPduo -> switch(info.getDeviceSelectionMode())
            {
                case SINGLE_TUNER_1 -> new RspDuoTuner1Controller(new ControlRspDuoTuner1Single(info), listener);
                case SINGLE_TUNER_2 -> new RspDuoTuner2Controller(new ControlRspDuoTuner2Single(info), listener);
                case MASTER_TUNER_1 -> new RspDuoTuner1Controller(new ControlRspDuoTuner1Master(info, bridge), listener);
                case SLAVE_TUNER_2 -> new RspDuoTuner2Controller(new ControlRspDuoTuner2Slave(info, bridge), listener);
            };
            default -> throw new RspException("Unsupported SDRplay model: " + info.getDeviceType());
        };
        return new RspTuner(controller, listener);
    }

    /**
     * Create a USB tuner
     * @param tunerClass to instantiate
     * @param portAddress usb
     * @param bus usb
     * @param tunerErrorListener to listen for errors from the tuner
     * @return instantiated tuner
     * @throws SourceException if the tuner class is unrecognized
     */
    public static Tuner getUsbTuner(TunerClass tunerClass, String portAddress, int bus,
                                    ITunerErrorListener tunerErrorListener) throws SourceException
    {
        switch(tunerClass)
        {
            case AIRSPY:
                return new AirspyTuner(new AirspyTunerController(bus, portAddress, tunerErrorListener),
                        tunerErrorListener);
            case AIRSPY_HF:
                return new AirspyHfTuner(new AirspyHfTunerController(bus, portAddress, tunerErrorListener),
                        tunerErrorListener);
            case HACKRF:
                return new HackRFTuner(new HackRFTunerController(bus, portAddress, tunerErrorListener),
                        tunerErrorListener);
            case HYDRASDR:
                return new HydraSdrTuner(new HydraSdrTunerController(bus, portAddress, tunerErrorListener),
                        tunerErrorListener);
            case RTL2832:
                return new RTL2832Tuner(new RTL2832TunerController(bus, portAddress, tunerErrorListener),
                        tunerErrorListener);
            default:
                throw new SourceException("Unrecognized tuner class [" + tunerClass + "]");
        }
    }

    /**
     * Creates an RTL-2832 embedded tuner instance.
     * @param tunerType to create
     * @param adapter exposing the RTL-2832 tuner controller functions
     * @return embedded tuner
     */
    public static EmbeddedTuner getRtlEmbeddedTuner(TunerType tunerType,
                                        RTL2832TunerController.ControllerAdapter adapter) throws SourceException
    {
        return switch(tunerType)
        {
            case ELONICS_E4000 -> new E4KEmbeddedTuner(adapter);
            case FITIPOWER_FC0013 -> new FC0013EmbeddedTuner(adapter);
            case RAFAELMICRO_R820T -> new R820TEmbeddedTuner(adapter);
            case RAFAELMICRO_R828D -> new R828DEmbeddedTuner(adapter);
            default -> throw new SourceException("Unsupported/Unrecognized Tuner Type: " + tunerType);
        };
    }

    /**
     * Creates a tuner configuration for the specified tuner type, unique ID and name
     */
    public static TunerConfiguration getTunerConfiguration(TunerType type, String uniqueID)
    {
        switch(type)
        {
            case AIRSPY_HF_PLUS:
                return new AirspyHfTunerConfiguration(uniqueID);
            case AIRSPY_R820T:
                return new AirspyTunerConfiguration(uniqueID);
            case ELONICS_E4000:
                return new E4KTunerConfiguration(uniqueID);
            case FITIPOWER_FC0013:
                return new FC0013TunerConfiguration(uniqueID);
            case HACKRF_JAWBREAKER:
            case HACKRF_ONE:
            case HACKRF_RAD1O:
                return new HackRFTunerConfiguration(uniqueID);
            case HYDRASDR_R828D:
                return new HydraSdrTunerConfiguration(uniqueID);
            case RAFAELMICRO_R820T:
                return new R820TTunerConfiguration(uniqueID);
            case RAFAELMICRO_R828D:
                return new R828DTunerConfiguration(uniqueID);
            case RECORDING:
                return RecordingTunerConfiguration.create();
            case RSP_1:
                return new Rsp1TunerConfiguration(uniqueID);
            case RSP_1A:
                return new Rsp1aTunerConfiguration(uniqueID);
            case RSP_1B:
                return new Rsp1bTunerConfiguration(uniqueID);
            case RSP_2:
                return new Rsp2TunerConfiguration(uniqueID);
            case RSP_DUO_1:
                return new RspDuoTuner1Configuration(uniqueID);
            case RSP_DUO_2:
                return new RspDuoTuner2Configuration(uniqueID);
            case RSP_DX:
                return new RspDxTunerConfiguration(uniqueID);
            default:
                throw new IllegalArgumentException("Unrecognized tuner type [" + type.name() + "]");
        }
    }

}
