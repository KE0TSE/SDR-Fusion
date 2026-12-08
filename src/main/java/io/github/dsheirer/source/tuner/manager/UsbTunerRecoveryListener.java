package io.github.dsheirer.source.tuner.manager;

/**
 * Receiver-owned channel recovery, invoked only by the hardware lifecycle worker. No tuner allocation/lifecycle lock
 * may be held while a listener stops or starts channels. Hardware callbacks never invoke these operations.
 */
public interface UsbTunerRecoveryListener
{
    UsbTunerRecoveryListener NONE = new UsbTunerRecoveryListener() {};

    default void tunerUnavailable(DiscoveredHardwareTuner tuner) {}

    default void tunerAvailable(DiscoveredHardwareTuner tuner) {}

    default void tunerDisabled(DiscoveredHardwareTuner tuner) {}

    default boolean hasInterruptedChannels(String tunerIdentity) { return false; }
}
