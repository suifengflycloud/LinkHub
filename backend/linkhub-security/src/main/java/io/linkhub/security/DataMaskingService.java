package io.linkhub.security;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Privacy protection engine that masks sensitive columns (PII, credentials, tokens)
 * in query result grids to prevent accidental exposure during screen-sharing or demos.
 */
@Service
public class DataMaskingService {

    private static final Set<String> SECRET_COLUMN_HINTS = Set.of(
            "password", "passwd", "pwd", "secret", "token", "api_key", "apikey",
            "access_key", "private_key", "salt", "hash", "credential"
    );

    private static final Set<String> PII_COLUMN_HINTS = Set.of(
            "phone", "mobile", "tel", "email", "mail", "id_card", "idcard",
            "ssn", "passport", "bank_card", "card_no", "credit_card", "address"
    );

    private static final Pattern EMAIL_PATTERN = Pattern.compile("^([^@\\s]{1,2})[^@\\s]*(@[^@\\s]+)$");
    private static final Pattern PHONE_PATTERN = Pattern.compile("^(\\+?\\d{0,3}[\\s-]?)?(\\d{3})\\d{4}(\\d{4})$");

    public boolean isSensitiveColumn(String columnName) {
        if (columnName == null) return false;
        String lower = columnName.toLowerCase(Locale.ROOT);
        for (String hint : SECRET_COLUMN_HINTS) {
            if (lower.contains(hint)) return true;
        }
        for (String hint : PII_COLUMN_HINTS) {
            if (lower.contains(hint)) return true;
        }
        return false;
    }

    public Object maskValue(String columnName, Object value) {
        if (value == null) return null;
        String lower = columnName == null ? "" : columnName.toLowerCase(Locale.ROOT);
        String str = String.valueOf(value);
        if (str.isEmpty()) return str;

        for (String secretHint : SECRET_COLUMN_HINTS) {
            if (lower.contains(secretHint)) {
                return "••••••••••••";
            }
        }

        if (lower.contains("email") || lower.contains("mail") || str.contains("@")) {
            var m = EMAIL_PATTERN.matcher(str);
            if (m.matches()) {
                return m.group(1) + "***" + m.group(2);
            }
        }

        if (lower.contains("phone") || lower.contains("mobile") || lower.contains("tel")) {
            var m = PHONE_PATTERN.matcher(str);
            if (m.matches()) {
                String prefix = m.group(1) == null ? "" : m.group(1);
                return prefix + m.group(2) + "****" + m.group(3);
            }
        }

        if (isSensitiveColumn(columnName)) {
            if (str.length() <= 4) {
                return "****";
            }
            return str.substring(0, 2) + "••••" + str.substring(str.length() - 2);
        }

        return value;
    }
}
