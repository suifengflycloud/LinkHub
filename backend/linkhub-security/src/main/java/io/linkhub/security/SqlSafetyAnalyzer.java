package io.linkhub.security;

import io.linkhub.common.enums.EnvironmentTag;
import io.linkhub.common.enums.SqlRiskLevel;
import io.linkhub.common.model.SqlSafetyReport;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.alter.Alter;
import net.sf.jsqlparser.statement.create.index.CreateIndex;
import net.sf.jsqlparser.statement.create.table.CreateTable;
import net.sf.jsqlparser.statement.create.view.CreateView;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.drop.Drop;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.truncate.Truncate;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.util.TablesNamesFinder;
import org.springframework.stereotype.Service;

/**
 * AST-based SQL Safety Guardrail powered by JSqlParser.
 * Prevents catastrophic production mistakes such as DELETE/UPDATE without WHERE,
 * accidental DROP/TRUNCATE, writable CTEs, chained DML/DDL, or writes on Read-Only connections.
 */
@Service
public class SqlSafetyAnalyzer {

    private static final Pattern MUTATING_KEYWORD_PATTERN = Pattern.compile(
            "(?i)\\b(DELETE|UPDATE|INSERT|DROP|TRUNCATE|ALTER|CREATE|MERGE|GRANT|REVOKE|EXEC|EXECUTE|CALL|COPY|ATTACH|DETACH|REPLACE|VACUUM|REINDEX)\\b"
    );
    private static final Pattern CRITICAL_DDL_PATTERN = Pattern.compile("(?i)\\b(DROP|TRUNCATE)\\b");
    private static final Pattern DELETE_UPDATE_PATTERN = Pattern.compile("(?i)\\b(DELETE|UPDATE)\\b");

    public SqlSafetyReport analyze(String sql, EnvironmentTag env, boolean readOnly) {
        List<String> warnings = new ArrayList<>();
        Set<String> tables = new LinkedHashSet<>();
        SqlRiskLevel highestRisk = SqlRiskLevel.SAFE;
        boolean writeOp = false;
        String primaryType = "UNKNOWN";

        String trimmed = sql == null ? "" : sql.trim();
        if (trimmed.isEmpty()) {
            return new SqlSafetyReport(SqlRiskLevel.SAFE, "EMPTY", false, false, false, List.of(), List.of());
        }

        try {
            Statements parsed = CCJSqlParserUtil.parseStatements(trimmed);
            List<Statement> stmts = parsed.getStatements();
            if (stmts.size() > 1) {
                warnings.add("Detected " + stmts.size() + " chained statements in a single execution.");
                highestRisk = maxRisk(highestRisk, SqlRiskLevel.MEDIUM);
            }
            for (Statement stmt : stmts) {
                try {
                    TablesNamesFinder<Void> finder = new TablesNamesFinder<>();
                    tables.addAll(finder.getTables(stmt));
                } catch (Exception ignored) {
                    // Best-effort table extraction
                }

                if (stmt instanceof Select select) {
                    if (primaryType.equals("UNKNOWN")) primaryType = "SELECT";
                    // Guard against writable CTEs (e.g. PostgreSQL WITH d AS (DELETE FROM ...))
                    String sanitizedSelect = stripCommentsAndLiterals(select.toString());
                    if (MUTATING_KEYWORD_PATTERN.matcher(sanitizedSelect).find()) {
                        writeOp = true;
                        primaryType = "WRITABLE_CTE";
                        highestRisk = maxRisk(highestRisk, SqlRiskLevel.HIGH);
                        warnings.add("Detected data-modifying operation embedded inside a SELECT/CTE statement.");
                    }
                } else if (stmt instanceof Insert) {
                    writeOp = true;
                    primaryType = "INSERT";
                    highestRisk = maxRisk(highestRisk, SqlRiskLevel.MEDIUM);
                } else if (stmt instanceof Update u) {
                    writeOp = true;
                    primaryType = "UPDATE";
                    if (u.getWhere() == null) {
                        highestRisk = maxRisk(highestRisk, SqlRiskLevel.CRITICAL);
                        warnings.add("CRITICAL: UPDATE statement has no WHERE clause and will modify every row in the table!");
                    } else {
                        highestRisk = maxRisk(highestRisk, SqlRiskLevel.MEDIUM);
                    }
                } else if (stmt instanceof Delete d) {
                    writeOp = true;
                    primaryType = "DELETE";
                    if (d.getWhere() == null) {
                        highestRisk = maxRisk(highestRisk, SqlRiskLevel.CRITICAL);
                        warnings.add("CRITICAL: DELETE statement has no WHERE clause and will erase every row in the table!");
                    } else {
                        highestRisk = maxRisk(highestRisk, SqlRiskLevel.HIGH);
                        warnings.add("DELETE operation permanently removes matching records.");
                    }
                } else if (stmt instanceof Drop) {
                    writeOp = true;
                    primaryType = "DROP";
                    highestRisk = maxRisk(highestRisk, SqlRiskLevel.CRITICAL);
                    warnings.add("CRITICAL: DROP permanently destroys database objects and data.");
                } else if (stmt instanceof Truncate) {
                    writeOp = true;
                    primaryType = "TRUNCATE";
                    highestRisk = maxRisk(highestRisk, SqlRiskLevel.CRITICAL);
                    warnings.add("CRITICAL: TRUNCATE immediately wipes all rows in the target table.");
                } else if (stmt instanceof Alter) {
                    writeOp = true;
                    primaryType = "ALTER";
                    highestRisk = maxRisk(highestRisk, SqlRiskLevel.HIGH);
                    warnings.add("DDL ALTER statement modifies live schema structure and may lock tables.");
                } else if (stmt instanceof CreateTable || stmt instanceof CreateIndex || stmt instanceof CreateView) {
                    writeOp = true;
                    primaryType = "CREATE";
                    highestRisk = maxRisk(highestRisk, SqlRiskLevel.MEDIUM);
                } else {
                    String stmtText = stmt.toString();
                    String upper = stmt.getClass().getSimpleName().toUpperCase(Locale.ROOT);
                    primaryType = upper;
                    if (!isPureReadOnlyStatement(stmtText)) {
                        writeOp = true;
                        highestRisk = maxRisk(highestRisk, SqlRiskLevel.MEDIUM);
                    }
                }
            }
        } catch (Exception parseFailure) {
            // Fallback lexical classification for vendor-specific dialect syntax (PRAGMA, EXPLAIN, SHOW, writable CTEs, etc.)
            String sanitized = stripCommentsAndLiterals(trimmed);
            String[] segments = sanitized.split(";");
            int nonEmptySegments = 0;
            for (String rawSeg : segments) {
                String seg = rawSeg.trim();
                if (seg.isEmpty()) continue;
                nonEmptySegments++;
                String upper = seg.toUpperCase(Locale.ROOT);
                String firstWord = upper.split("\\s+")[0];

                boolean hasMutating = MUTATING_KEYWORD_PATTERN.matcher(seg).find();
                boolean startsReadOnly = isReadOnlyPrefix(upper);

                if (startsReadOnly && !hasMutating) {
                    if (primaryType.equals("UNKNOWN")) primaryType = firstWord;
                    // Guard against PRAGMA mutations like PRAGMA journal_mode = DELETE
                    if ("PRAGMA".equals(firstWord) && seg.contains("=")) {
                        writeOp = true;
                        highestRisk = maxRisk(highestRisk, SqlRiskLevel.MEDIUM);
                        warnings.add("PRAGMA assignment modifies database connection/file settings.");
                    }
                } else if (CRITICAL_DDL_PATTERN.matcher(seg).find()) {
                    writeOp = true;
                    primaryType = upper.startsWith("DROP") ? "DROP" : upper.startsWith("TRUNCATE") ? "TRUNCATE" : firstWord;
                    highestRisk = maxRisk(highestRisk, SqlRiskLevel.CRITICAL);
                    warnings.add("CRITICAL: Destructive DDL command detected.");
                } else if (DELETE_UPDATE_PATTERN.matcher(seg).find()) {
                    writeOp = true;
                    primaryType = upper.startsWith("WITH") ? "WRITABLE_CTE" : firstWord;
                    if (!upper.contains(" WHERE ")) {
                        highestRisk = maxRisk(highestRisk, SqlRiskLevel.CRITICAL);
                        warnings.add("CRITICAL: " + primaryType + " without WHERE clause detected.");
                    } else {
                        highestRisk = maxRisk(highestRisk, SqlRiskLevel.HIGH);
                        warnings.add("Mutating " + primaryType + " operation detected.");
                    }
                } else {
                    writeOp = true;
                    primaryType = firstWord;
                    highestRisk = maxRisk(highestRisk, SqlRiskLevel.MEDIUM);
                }
            }
            if (nonEmptySegments > 1) {
                warnings.add("Detected " + nonEmptySegments + " chained statements in fallback lexical analysis.");
                highestRisk = maxRisk(highestRisk, SqlRiskLevel.MEDIUM);
            }
        }

        boolean isProd = env == EnvironmentTag.PROD;
        if (isProd && writeOp) {
            warnings.add("Target connection is marked as PRODUCTION environment.");
        }

        boolean blockedByReadOnly = readOnly && writeOp;
        boolean requiresConfirmation = !blockedByReadOnly && (
                highestRisk == SqlRiskLevel.CRITICAL
                        || (isProd && (highestRisk == SqlRiskLevel.HIGH || writeOp))
        );

        return new SqlSafetyReport(
                highestRisk,
                primaryType,
                writeOp,
                requiresConfirmation,
                blockedByReadOnly,
                warnings,
                new ArrayList<>(tables)
        );
    }

    private boolean isPureReadOnlyStatement(String stmtSql) {
        String sanitized = stripCommentsAndLiterals(stmtSql).trim();
        if (sanitized.isEmpty()) return true;
        String upper = sanitized.toUpperCase(Locale.ROOT);
        if (!isReadOnlyPrefix(upper)) return false;
        if (upper.startsWith("PRAGMA") && sanitized.contains("=")) return false;
        return !MUTATING_KEYWORD_PATTERN.matcher(sanitized).find();
    }

    private boolean isReadOnlyPrefix(String upper) {
        return upper.startsWith("SELECT")
                || upper.startsWith("SHOW")
                || upper.startsWith("EXPLAIN")
                || upper.startsWith("DESCRIBE")
                || upper.startsWith("DESC ")
                || upper.equals("DESC")
                || upper.startsWith("PRAGMA")
                || upper.startsWith("WITH");
    }

    /**
     * Strips SQL comments (-- ... and /* ... *&#47;) and single/double-quoted string literals
     * so lexical keyword detection cannot be fooled by comments or false-positive on string values.
     */
    private String stripCommentsAndLiterals(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        int len = sql.length();
        int i = 0;
        while (i < len) {
            char c = sql.charAt(i);
            if (c == '-' && i + 1 < len && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < len && sql.charAt(i) != '\n') i++;
                out.append(' ');
            } else if (c == '/' && i + 1 < len && sql.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < len && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) i++;
                i = Math.min(len, i + 2);
                out.append(' ');
            } else if (c == '\'' || c == '"') {
                char quote = c;
                i++;
                while (i < len) {
                    if (sql.charAt(i) == quote) {
                        if (i + 1 < len && sql.charAt(i + 1) == quote) {
                            i += 2;
                        } else {
                            i++;
                            break;
                        }
                    } else {
                        i++;
                    }
                }
                out.append(" '' ");
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private SqlRiskLevel maxRisk(SqlRiskLevel a, SqlRiskLevel b) {
        return a.ordinal() >= b.ordinal() ? a : b;
    }
}
