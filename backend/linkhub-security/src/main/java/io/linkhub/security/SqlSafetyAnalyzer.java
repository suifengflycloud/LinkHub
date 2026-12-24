package io.linkhub.security;

import io.linkhub.common.enums.EnvironmentTag;
import io.linkhub.common.enums.SqlRiskLevel;
import io.linkhub.common.model.SqlSafetyReport;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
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
 * accidental DROP/TRUNCATE, or writes on Read-Only connections.
 */
@Service
public class SqlSafetyAnalyzer {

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

                if (stmt instanceof Select) {
                    if (primaryType.equals("UNKNOWN")) primaryType = "SELECT";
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
                    String upper = stmt.getClass().getSimpleName().toUpperCase(Locale.ROOT);
                    primaryType = upper;
                    if (!isReadOnlyKeyword(trimmed)) {
                        writeOp = true;
                        highestRisk = maxRisk(highestRisk, SqlRiskLevel.MEDIUM);
                    }
                }
            }
        } catch (Exception parseFailure) {
            // Fallback lexical classification for vendor-specific dialect syntax (PRAGMA, EXPLAIN, SHOW, etc.)
            String upper = stripLeadingComments(trimmed).toUpperCase(Locale.ROOT);
            if (upper.startsWith("SELECT") || upper.startsWith("SHOW") || upper.startsWith("DESCRIBE")
                    || upper.startsWith("DESC ") || upper.startsWith("EXPLAIN") || upper.startsWith("PRAGMA")
                    || upper.startsWith("WITH")) {
                primaryType = upper.split("\\s+")[0];
            } else if (upper.startsWith("DROP") || upper.startsWith("TRUNCATE")) {
                writeOp = true;
                primaryType = upper.split("\\s+")[0];
                highestRisk = SqlRiskLevel.CRITICAL;
                warnings.add("CRITICAL: Destructive DDL command detected.");
            } else if (upper.startsWith("DELETE") || upper.startsWith("UPDATE")) {
                writeOp = true;
                primaryType = upper.split("\\s+")[0];
                if (!upper.contains(" WHERE ")) {
                    highestRisk = SqlRiskLevel.CRITICAL;
                    warnings.add("CRITICAL: " + primaryType + " without WHERE clause detected.");
                } else {
                    highestRisk = SqlRiskLevel.HIGH;
                }
            } else {
                writeOp = true;
                primaryType = upper.split("\\s+")[0];
                highestRisk = SqlRiskLevel.MEDIUM;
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

    private boolean isReadOnlyKeyword(String sql) {
        String upper = stripLeadingComments(sql).toUpperCase(Locale.ROOT);
        return upper.startsWith("SELECT")
                || upper.startsWith("SHOW")
                || upper.startsWith("EXPLAIN")
                || upper.startsWith("DESCRIBE")
                || upper.startsWith("PRAGMA")
                || upper.startsWith("WITH");
    }

    private String stripLeadingComments(String sql) {
        String s = sql.trim();
        while (s.startsWith("--") || s.startsWith("/*")) {
            if (s.startsWith("--")) {
                int nl = s.indexOf('\n');
                s = nl >= 0 ? s.substring(nl + 1).trim() : "";
            } else {
                int end = s.indexOf("*/");
                s = end >= 0 ? s.substring(end + 2).trim() : "";
            }
        }
        return s;
    }

    private SqlRiskLevel maxRisk(SqlRiskLevel a, SqlRiskLevel b) {
        return a.ordinal() >= b.ordinal() ? a : b;
    }
}
