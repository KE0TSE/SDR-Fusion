/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.module.decode.p25.audio;

import io.github.dsheirer.audio.call.CallLegId;
import io.github.dsheirer.audio.call.CallLegSource;
import io.github.dsheirer.module.decode.p25.phase1.message.ldu.LDUMessage;

/** Clear Phase 1 group voice. A null LDU ends the physical leg. Copy IMBE frames on the output worker. */
public record P25VoiceEvent(CallLegId leg, CallLegSource source, int talkgroup, int radio, LDUMessage ldu)
{
}
