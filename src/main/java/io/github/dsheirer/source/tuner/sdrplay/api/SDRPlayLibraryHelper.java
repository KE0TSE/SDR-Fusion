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

package io.github.dsheirer.source.tuner.sdrplay.api;

import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.commons.lang3.SystemUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Optional-support status for discovery. jSDRPlay owns native loading and API connections. */
public class SDRPlayLibraryHelper
{
    private SDRPlayLibraryHelper()
    {
        /* utility class */
    }

    private static final Logger mLog = LoggerFactory.getLogger(SDRPlayLibraryHelper.class);
    private static final String SDRPLAY_API_PATH_LINUX = "/usr/local/lib/libsdrplay_api.so";
    private static final String SDRPLAY_API_PATH_MAC_OS = "/usr/local/lib/libsdrplay_api.dylib";
    private static final String SDRPLAY_API_PATH_MAC_OS_ALTERNATE = "/usr/local/lib/libsdrplay_api.so";

    public static final boolean LOADED;
    public static final Path LIBRARY_PATH;
    public static final LoadState LOAD_STATE;

    /** Missing optional support is different from an installed library that could not be loaded. */
    public enum LoadState { AVAILABLE, NOT_INSTALLED, LOAD_FAILED }

    static
    {
        Path libraryPath = resolveSDRplayLibraryPath();
        LIBRARY_PATH = libraryPath != null ? libraryPath : Path.of("");
        LoadState state;
        try
        {
            io.github.dsheirer.sdrplay.SDRplay.libraryLocation();
            state = LoadState.AVAILABLE;
        }
        catch(io.github.dsheirer.sdrplay.SDRplayException | LinkageError failure)
        {
            state = libraryPath != null && Files.isRegularFile(libraryPath) ?
                LoadState.LOAD_FAILED : LoadState.NOT_INSTALLED;
        }
        LOAD_STATE = state;
        LOADED = state == LoadState.AVAILABLE;
    }

    /**
     * Identifies the java library path for the sdrplay api library at runtime.
     */
    public static String getSDRplayLibraryPath()
    {
        return LIBRARY_PATH.toString();
    }

    /**
     * Resolves the platform-specific SDRplay native library path.
     */
    private static Path resolveSDRplayLibraryPath()
    {
        if(SystemUtils.IS_OS_WINDOWS)
        {
            return SDRPlayLibraryPathResolver.resolveWindows(System.getenv("ProgramFiles"), System::mapLibraryName)
                    .orElse(null);
        }
        else if(SystemUtils.IS_OS_LINUX)
        {
            return Path.of(SDRPLAY_API_PATH_LINUX);
        }
        else if(SystemUtils.IS_OS_MAC_OSX)
        {
            //API versions 3.14 and earlier used a (.so) extension and 3.15 and later use the (.dylib) extension
            if(Files.exists(Path.of(SDRPLAY_API_PATH_MAC_OS)))
            {
                return Path.of(SDRPLAY_API_PATH_MAC_OS);
            }
            else
            {
                return Path.of(SDRPLAY_API_PATH_MAC_OS_ALTERNATE);
            }
        }

        mLog.debug("No platform-specific SDRplay API library path is configured for this operating system");
        return null;
    }
}
