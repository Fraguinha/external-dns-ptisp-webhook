package com.fraguinha.externaldns.ptisp.model;

import java.util.Set;

public final class WebhookConstants {
    public static final String CONTENT_TYPE = "application/external.dns.webhook+json;version=1";
    public static final String PROVIDER_NAME_HEADER = "X-External-Dns-Provider-Name";
    public static final String PROVIDER_NAME = "ptisp";
    public static final long DEFAULT_TTL = 300L;
    public static final Set<String> SUPPORTED_RECORD_TYPES = Set.of("A", "CNAME", "TXT");

    private WebhookConstants() {
    }
}
