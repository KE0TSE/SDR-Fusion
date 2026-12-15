// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.dsheirer.audio.codec.mbe.decrypt;

import io.github.dsheirer.audio.codec.mbe.decrypt.dmr.DmrAmbeAdapter;
import io.github.dsheirer.bits.BinaryMessage;
import io.github.dsheirer.identifier.IdentifierCollection;
import io.github.dsheirer.module.decode.dmr.identifier.DMRRadio;
import io.github.dsheirer.module.decode.dmr.identifier.DMRTalkgroup;
import io.github.dsheirer.preference.encryption.VoiceEncryptionAlgorithm;
import io.github.dsheirer.preference.encryption.VoiceEncryptionKey;
import io.github.dsheirer.preference.encryption.VoiceEncryptionProtocol;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MotorolaBasicPrivacyTest
{
    private static final int BP = VoiceEncryptionAlgorithm.DMR_MOTOROLA_BASIC_PRIVACY.getValue();
    private final VoiceFrameDecryptorFactory mFactory = new VoiceFrameDecryptorFactory();
    private final VoiceEncryptionContext mContext = new VoiceEncryptionContext(VoiceEncryptionProtocol.DMR, BP, 0,
        null, 1, new IdentifierCollection(List.of(DMRTalkgroup.create(91))));

    @Test
    void matchesRadioFoundryVoiceFixtures() throws Exception
    {
        // Synthetic 49-bit parameters processed by the original RadioFoundry C routine at 0a3e13537553.
        // Fixed expected values catch errors that a round trip through the Java code alone would hide.
        checkFrame("01", "1100101010101011010010011010110101000101101101010",
                         "1101010110101011010101101010110101011010101101010");
        checkFrame("25", "1100010001100001101001001000000000100111100001100",
                         "1011010101101010110101011010101101010110101011010");
        checkFrame("FF", "0011010101011100001011011001110001001101010111010",
                         "1010110101011010101101010110101011010101101010110");
    }

    private void checkFrame(String number, String protectedBits, String clearBits) throws Exception
    {
        VoiceFrameDecryptor decoder = mFactory.create(mContext, configured(number)).orElseThrow();
        byte[] input = encode(protectedBits);
        byte[] clear = encode(clearBits);
        for(int i = 0; i < 20; i++) assertArrayEquals(clear, decoder.decrypt(input));
        decoder.reset();
        decoder.skipVoiceFrames(13);
        assertArrayEquals(clear, decoder.decrypt(BinaryMessage.from(input)).getBytes());
        assertArrayEquals(encode(protectedBits), input);
        assertThrows(VoiceFrameDecryptionException.class, () -> decoder.decrypt(new byte[8]));
        assertThrows(VoiceFrameDecryptionException.class, () -> decoder.decrypt(new BinaryMessage(71)));
    }

    private static byte[] encode(String parameters) throws VoiceFrameDecryptionException
    {
        boolean[] voice = new boolean[49];
        for(int i = 0; i < voice.length; i++) voice[i] = parameters.charAt(i) == '1';
        return DmrAmbeAdapter.encodeVoice49To9(voice);
    }

    @Test
    void rejectsUnusableOrAmbiguousChoices()
    {
        for(String invalid: List.of("00", "", "0", "0102", "XX"))
        {
            assertTrue(mFactory.create(mContext, configured(invalid)).isEmpty());
        }
        VoiceEncryptionKey first = configured("01");
        VoiceEncryptionKey second = configured("02");
        VoiceEncryptionKeyResolver resolver = new VoiceEncryptionKeyResolver(List.of(first, second));
        assertTrue(resolver.resolve(mContext).isEmpty());
        second.setEnabled(false);
        assertSame(first, resolver.resolve(mContext).orElseThrow());
        assertTrue(resolver.resolve(new VoiceEncryptionContext(VoiceEncryptionProtocol.DMR, BP, 0, null, 1,
            new IdentifierCollection(List.of(DMRTalkgroup.create(910), DMRRadio.createFrom(91))))).isEmpty());
        assertTrue(resolver.resolve(new VoiceEncryptionContext(VoiceEncryptionProtocol.DMR, BP, 0, null, 1,
            new IdentifierCollection(List.of(DMRRadio.createTo(91))))).isEmpty());
        first.setScope(null);
        assertTrue(resolver.resolve(mContext).isEmpty());
    }

    private static VoiceEncryptionKey configured(String hex)
    {
        VoiceEncryptionKey key = new VoiceEncryptionKey();
        key.setProtocol(VoiceEncryptionProtocol.DMR);
        key.setAlgorithmId(BP);
        key.setKeyHex(hex);
        key.setScope("Talkgroup 91");
        return key;
    }
}
