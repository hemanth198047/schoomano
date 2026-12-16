package com.schoomano.security;

/**
 * Issuer + subject as asserted by the identity provider (or the dev token filter). {@code verifiedEmail} is set only when the
 * provider says the email address is verified; it is used to accept a staff invitation, never to find an existing sign-in.
 */
public record ExternalIdentity(String issuer, String subject, String verifiedEmail) {
    public ExternalIdentity(String issuer, String subject) {
        this(issuer, subject, null);
    }
}
