package com.fraguinha.externaldns.ptisp.util;

import java.util.regex.Pattern;

public final class DnsUtils {

    private static final Pattern APEX_REGISTRY_LABEL = Pattern.compile("_[^.]+\\.(?:a|aaaa|cname|txt)",
            Pattern.CASE_INSENSITIVE);

    private DnsUtils() {
    }

    public static String removeTrailingDot(final String val) {
        return switch (val) {
            case null -> "";
            case "" -> "";
            case final String s when s.endsWith(".") -> s.substring(0, s.length() - 1);
            case final String s -> s;
        };
    }

    public static String removeQuotes(final String val) {
        return switch (val) {
            case null -> "";
            case "" -> "";
            case final String s when s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2 ->
                s.substring(1, s.length() - 1);
            case final String s -> s;
        };
    }

    public static String ensureTrailingDot(final String val) {
        return switch (val) {
            case null -> "";
            case "" -> "";
            case final String s when s.endsWith(".") -> s;
            case final String s -> s + ".";
        };
    }

    public static String ensureQuotes(final String val) {
        return switch (val) {
            case null -> "\"\"";
            case "" -> "\"\"";
            case final String s when s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2 -> s;
            case final String s -> "\"" + s + "\"";
        };
    }

    public static String toPtispTxtName(final String name, final String domain) {
        if (!name.endsWith("-" + domain)) {
            return name;
        }
        final String relative = name.substring(0, name.length() - domain.length() - 1);
        return DnsUtils.isApexRegistryLabel(relative) ? relative + "." + domain : name;
    }

    public static String fromPtispTxtName(final String name, final String domain) {
        if (!name.endsWith("." + domain)) {
            return name;
        }
        final String relative = name.substring(0, name.length() - domain.length() - 1);
        return DnsUtils.isApexRegistryLabel(relative) ? relative + "-" + domain : name;
    }

    private static boolean isApexRegistryLabel(final String relative) {
        return DnsUtils.APEX_REGISTRY_LABEL.matcher(relative).matches();
    }
}
