/* Copyright (C) 2026 Dennis Sheirer. SPDX-License-Identifier: GPL-3.0-or-later */
package io.github.dsheirer.audio.codec.mbe;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Worker-only codec publication; a completed file is visible only after its closed temporary file is renamed. */
public final class MbeRecordingFiles
{
    private static final ObjectWriter WRITER = new ObjectMapper().writerWithDefaultPrettyPrinter();

    private MbeRecordingFiles() {}

    public static Path companionPath(Path audio)
    {
        String name = java.util.Objects.requireNonNull(audio.getFileName(), "Recording filename is required").toString();
        int extension = name.lastIndexOf('.');
        return audio.resolveSibling((extension > 0 ? name.substring(0, extension) : name) + ".mbe");
    }

    /** The owning recording worker reserves the final name; existing files and symlinks are never its replacements. */
    public static void write(MBECallSequence sequence, Path path) throws IOException
    {
        refuseExisting(path);
        Path parent = path.getParent() != null ? path.getParent() : Path.of(".");
        Path temporary = Files.createTempFile(parent, ".mbe-", ".tmp");
        try
        {
            try(OutputStream output = Files.newOutputStream(temporary))
            {
                WRITER.writeValue(output, sequence);
            }
            refuseExisting(path);
            // No non-atomic fallback: folder watchers must never receive a partial codec recording.
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE);
        }
        finally
        {
            Files.deleteIfExists(temporary);
        }
    }

    private static void refuseExisting(Path path) throws FileAlreadyExistsException
    {
        if(Files.exists(path, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(path.toString());
    }
}
