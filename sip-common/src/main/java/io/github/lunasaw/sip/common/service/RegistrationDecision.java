package io.github.lunasaw.sip.common.service;

/** Result of the deployment's REGISTER policy. Only VERIFIED attests to a credential check. */
public enum RegistrationDecision {
    /** Reject the SIP request. */
    DENIED,
    /** Accept the SIP request without granting a trusted registration. */
    UNVERIFIED,
    /** The supplier verified the credentials for this exact user and request. */
    VERIFIED
}
