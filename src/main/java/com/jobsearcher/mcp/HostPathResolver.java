package com.jobsearcher.mcp;

import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves a file path handed in by an MCP caller to a readable file on this machine. The backend usually
 * runs in Docker under WSL while callers live on the Windows host, so a Windows path ({@code E:\cv.pdf})
 * is also tried under WSL's drive mount ({@code /mnt/e/cv.pdf}).
 */
@Component
class HostPathResolver {

    private static final Pattern WINDOWS_DRIVE_PATH = Pattern.compile("^([A-Za-z]):[\\\\/](.*)$");
    private static final String WSL_MOUNT_ROOT = "/mnt/";

    /** First candidate that is an existing regular file, or empty when none is. */
    Optional<Path> resolve(String rawPath) {
        return candidates(rawPath).stream().filter(Files::isRegularFile).findFirst();
    }

    /** Every location tried for {@code rawPath}, in order — for a "not found" error message. */
    List<Path> candidates(String rawPath) {
        List<Path> result = new ArrayList<>();
        toPath(rawPath).ifPresent(result::add);
        Matcher drive = WINDOWS_DRIVE_PATH.matcher(rawPath.trim());
        if (drive.matches()) {
            String rest = drive.group(2).replace('\\', '/');
            toPath(WSL_MOUNT_ROOT + drive.group(1).toLowerCase(Locale.ROOT) + "/" + rest).ifPresent(result::add);
        }
        return result;
    }

    private static Optional<Path> toPath(String value) {
        try {
            return Optional.of(Path.of(value));
        } catch (InvalidPathException e) {
            return Optional.empty();
        }
    }
}
