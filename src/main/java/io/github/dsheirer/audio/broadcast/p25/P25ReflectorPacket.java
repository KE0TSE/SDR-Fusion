/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.audio.broadcast.p25;

/** P25Network UDP records for a new clear group stream, matching Open25's p25reflector/record.go. */
final class P25ReflectorPacket
{
    static final int MAX_RADIO_ID = 0xFFFFFB; // Open25 gateway admission limit
    private static final byte[] LDU_HEADER = {2, 2, 12, 11, 18, 100, 0, 0, (byte)0x80};

    private P25ReflectorPacket() {}

    static boolean isControl(byte[] packet, int length)
    {
        if(length != 11 || packet.length < length || (packet[0] != (byte)0xF0 && packet[0] != (byte)0xF1))
            return false;
        boolean hasCallsign = false;
        for(int i = 1; i < length; i++)
        {
            if(packet[i] < ' ' || packet[i] > '~') return false;
            if(packet[i] != ' ') hasCallsign = true;
        }
        return hasCallsign;
    }

    static byte[] voice(int radio, int talkgroup, int index, byte[] word)
    {
        if(radio < 1 || radio > MAX_RADIO_ID || talkgroup < 1 || talkgroup > 65534 ||
            index < 0 || index >= 18 || word.length != 11)
            throw new IllegalArgumentException("Invalid P25 reflector voice identity, position or IMBE word");

        int kind = 0x62 + index;
        int offset = switch(kind)
        {
            case 0x62, 0x6B -> 10;
            case 0x63, 0x6C -> 1;
            case 0x6A, 0x73 -> 4;
            default -> 5;
        };
        byte[] packet = new byte[offset + word.length + (offset == 1 ? 2 : 1)];
        packet[0] = (byte)kind;
        // P25Network.cpp (MMDVMHost f030273e). Zero-initialized fields give standard group LC,
        // zero MI, key ID and low-speed data. Each LDU carries nine packed IMBE words.
        switch(kind)
        {
            case 0x62, 0x6B -> System.arraycopy(LDU_HEADER, 0, packet, 1, LDU_HEADER.length);
            case 0x6A, 0x73 -> packet[3] = 2;
            default -> packet[packet.length - 1] = 2;
        }
        switch(kind)
        {
            case 0x65 -> put24(packet, talkgroup);
            case 0x66 -> put24(packet, radio);
            case 0x67 -> put24(packet, 0xF09D6A);
            case 0x68 -> put24(packet, 0x19D426);
            case 0x69 -> put24(packet, 0xE0EB7B);
            case 0x70 -> packet[1] = (byte)0x80;
            case 0x71 -> put24(packet, 0xACB8A4);
            case 0x72 -> put24(packet, 0x9BDC75);
        }
        System.arraycopy(word, 0, packet, offset, word.length);
        return packet;
    }

    private static void put24(byte[] packet, int value)
    {
        packet[1] = (byte)(value >>> 16);
        packet[2] = (byte)(value >>> 8);
        packet[3] = (byte)value;
    }

    static byte[] end()
    {
        byte[] packet = new byte[17];
        packet[0] = (byte)0x80;
        return packet;
    }
}
