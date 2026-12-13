package com.jobsearcher.mcp;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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

    /** Host folder shared with the container; callers (external models) should save output files here. */
    static final String DEFAULT_SHARED_HOST_DIR = "C:/job-searcher-shared";
    static final String DEFAULT_SHARED_CONTAINER_DIR = "/app/shared";
    /** Sentence appended to MCP tool descriptions so a calling model knows where output files must go. */
    static final String OUTPUT_DIR_HINT = "Output files (CV PDFs, documents) must be saved under "
            + "C:\\job-searcher-shared\\out — the only host folder the backend container can read.";

    private final String sharedHostDir;
    private final String sharedContainerDir;

    HostPathResolver() {
        this(DEFAULT_SHARED_HOST_DIR, DEFAULT_SHARED_CONTAINER_DIR);
    }

    @Autowired
    HostPathResolver(@Value("${shared.dir.host:" + DEFAULT_SHARED_HOST_DIR + "}") String sharedHostDir,
                     @Value("${shared.dir.container:" + DEFAULT_SHARED_CONTAINER_DIR + "}") String sharedContainerDir) {
        this.sharedHostDir = sharedHostDir.replace('\\', '/').replaceAll("/+$", "");
        this.sharedContainerDir = sharedContainerDir.replaceAll("/+$", "");
    }

    /** First candidate that is an existing regular file, or empty when none is. */
    Optional<Path> resolve(String rawPath) {
        return candidates(rawPath).stream().filter(Files::isRegularFile).findFirst();
    }

    /** Every location tried for {@code rawPath}, in order — for a "not found" error message. */
    List<Path> candidates(String rawPath) {
        List<Path> result = new ArrayList<>();
        String normalized = rawPath.trim().replace('\\', '/');
        if (normalized.regionMatches(true, 0, sharedHostDir + "/", 0, sharedHostDir.length() + 1)) {
            toPath(sharedContainerDir + normalized.substring(sharedHostDir.length())).ifPresent(result::add);
        }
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
