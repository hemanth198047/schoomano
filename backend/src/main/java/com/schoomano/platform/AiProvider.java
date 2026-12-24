package com.schoomano.platform;

import java.util.Optional;

/**
 * The optional AI assistant (M28). The assistant only ever receives text a person typed into a request; it is never given
 * student records, and nothing in the product depends on it. Only the "no provider" adapter exists. A real model service is
 * an outside party the school or host contracts; it plugs in by defining its own primary bean of this type.
 */
public interface AiProvider {

    /** Whether a model is connected. */
    boolean configured();

    /** A draft for the instruction and the person's own text, or empty when the model gave nothing usable. */
    Optional<String> complete(String instruction, String text);
}
