package com.schoomano.platform;

import java.util.Optional;

/**
 * The malware check every uploaded file passes through, after the size and type rules and before anything is stored.
 * Only the pass-through adapter exists. A real scanner (a ClamAV daemon, or a cloud scanning service) needs a server the school
 * or host runs, and plugs in by defining its own bean of this type.
 */
public interface FileScanner {

    /** The reason to refuse the file (for example the name of the threat found), or empty when the file is clean. */
    Optional<String> refusal(byte[] bytes, String contentType);
}
