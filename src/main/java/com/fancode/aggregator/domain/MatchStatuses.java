package com.fancode.aggregator.domain;

import java.util.regex.Pattern;

/** Status vocabulary shared by ingestion and client queries. */
public final class MatchStatuses {
    public static final String PATTERN = "scheduled|live|innings_break|completed|abandoned";
    private static final Pattern VALID_STATUS = Pattern.compile(PATTERN);

    private MatchStatuses() {}

    public static boolean isValid(String status) {
        return status != null && VALID_STATUS.matcher(status).matches();
    }
}
