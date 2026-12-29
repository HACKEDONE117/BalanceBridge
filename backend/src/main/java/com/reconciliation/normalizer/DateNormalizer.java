package com.reconciliation.normalizer;

import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

@Component
public class DateNormalizer {

    private static DateTimeFormatter fmt(String pattern) {
        return new DateTimeFormatterBuilder()
                .parseCaseInsensitive()
                .appendPattern(pattern)
                .toFormatter(Locale.ENGLISH);
    }

    private static final List<DateTimeFormatter> FORMATTERS = Arrays.asList(
            fmt("yyyy-MM-dd"),
            fmt("dd/MM/yyyy"),
            fmt("dd/MM/yy"),
            fmt("dd-MM-yyyy"),
            fmt("dd-MM-yy"),
            fmt("MM/dd/yyyy"),
            fmt("MM/dd/yy"),
            fmt("yyyy/MM/dd"),
            fmt("dd-MMM-yyyy"),
            fmt("dd-MMM-yy"),
            fmt("dd MMM yyyy"),
            fmt("d MMM yyyy"),
            fmt("d-MMM-yyyy"),
            fmt("d-MMM-yy"),
            fmt("dd.MM.yyyy"),
            fmt("dd.MM.yy"),
            fmt("yyyy.MM.dd")
    );

    public LocalDate normalizeDate(String dateStr) {
        if (dateStr == null || dateStr.trim().isEmpty()) {
            return null;
        }

        String cleaned = dateStr.replaceAll("[\\r\\n]+", " ")
                .replaceAll("-\\s+", "-")
                .replaceAll("\\s+-", "-")
                .replaceAll("\\s+", " ")
                .trim();
        if (cleaned.contains(" ")) {
            String firstPart = cleaned.split(" ")[0];
            if (firstPart.length() >= 8 && firstPart.matches(".*\\d{2,4}$")) {
                cleaned = firstPart;
            }
        }

        for (DateTimeFormatter formatter : FORMATTERS) {
            try {
                return LocalDate.parse(cleaned, formatter);
            } catch (DateTimeParseException ignored) {
            }
        }

        // RegEx fallback for date embedded inside string (numeric or dd-MMM-yyyy)
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(\\d{1,2}[/\\.\\-](?:\\d{1,2}|[A-Za-z]{3})[/\\.\\-]\\d{2,4})").matcher(cleaned);
        if (matcher.find()) {
            String extracted = matcher.group(1);
            for (DateTimeFormatter formatter : FORMATTERS) {
                try {
                    return LocalDate.parse(extracted, formatter);
                } catch (DateTimeParseException ignored) {
                }
            }
        }

        return null;
    }
}
