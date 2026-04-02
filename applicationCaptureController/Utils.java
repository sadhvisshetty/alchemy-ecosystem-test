package com.example.loanprocessing;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import java.util.regex.Pattern;

public final class Utils {
    public static final Pattern PAN_REGEX = Pattern.compile("^[A-Z]{5}[0-9]{4}[A-Z]$");
    public static final Pattern MOBILE_REGEX = Pattern.compile("^[6-9]\\d{9}$");
    public static final Pattern EMAIL_REGEX = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private Utils() {}

    public static String nowIso() {
        return DateTimeFormatter.ISO_INSTANT.format(Instant.now());
    }

    public static String generateApplicationId() {
        String ns = UUID.randomUUID().toString().replace("-", "");
        long ts = System.currentTimeMillis();
        return "APP-" + ns.substring(0, 8) + "-" + ts;
    }

    public static String mask(String value) {
        if (value == null || value.isEmpty()) return value;
        if (value.contains("@")) {
            String[] parts = value.split("@", 2);
            String name = parts[0];
            String masked;
            if (name.length() <= 2) {
                masked = name.substring(0, 1) + "*";
            } else {
                masked = name.substring(0, 1) + repeat("*", Math.max(0, name.length() - 2)) + name.substring(name.length() - 1);
            }
            return masked + "@" + parts[1];
        }
        if (value.length() <= 4) {
            return repeat("*", value.length());
        }
        return value.substring(0, 2) + repeat("*", Math.max(0, value.length() - 4)) + value.substring(value.length() - 2);
    }

    private static String repeat(String s, int n) {
        if (n <= 0) return "";
        return new String(new char[n]).replace("\0", s);
    }
}