package io.linkhub.core;

import io.linkhub.common.model.DatabaseObjectSummary;
import io.linkhub.common.model.ErDiagramModel;
import io.linkhub.common.model.TableDetails;
import io.linkhub.spi.RdbmsDriver;
import io.linkhub.spi.ResolvedEndpoint;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Service;

/**
 * Introspects an entire database/schema to construct an interactive ER Entity-Relationship diagram
 * with degree-weighted auto-layout coordinates so hub tables and child tables render cleanly without overlap.
 */
@Service
public class ErDiagramService {

    private final EndpointResolver endpointResolver;
    private final DriverRegistry driverRegistry;

    public ErDiagramService(EndpointResolver endpointResolver, DriverRegistry driverRegistry) {
        this.endpointResolver = endpointResolver;
        this.driverRegistry = driverRegistry;
    }

    public ErDiagramModel buildErDiagram(String connectionId, String database, String schema) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        RdbmsDriver driver = driverRegistry.getRdbmsDriver(endpoint.profile().type());

        List<DatabaseObjectSummary> objects = driver.listTables(endpoint, database, schema);
        List<DatabaseObjectSummary> onlyTables = objects.stream()
                .filter(o -> "TABLE".equalsIgnoreCase(o.type()) || "BASE TABLE".equalsIgnoreCase(o.type()))
                .limit(80)
                .toList();

        List<TableDetails> allDetails = new ArrayList<>(onlyTables.size());
        Map<String, Integer> relationDegree = new HashMap<>();
        List<ErDiagramModel.ErRelationEdge> edges = new ArrayList<>();

        int maxConcurrency = endpoint.profile().type() == io.linkhub.common.enums.DataSourceType.SQLITE ? 2 : 5;
        Semaphore permits = new Semaphore(maxConcurrency);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<TableDetails>> futures = new ArrayList<>(onlyTables.size());
            for (DatabaseObjectSummary tbl : onlyTables) {
                futures.add(executor.submit(() -> {
                    permits.acquire();
                    try {
                        return driver.getTableDetails(endpoint, database, schema, tbl.name());
                    } catch (Exception ignored) {
                        return null;
                    } finally {
                        permits.release();
                    }
                }));
            }
            for (Future<TableDetails> future : futures) {
                try {
                    TableDetails details = future.get();
                    if (details != null) {
                        allDetails.add(details);
                        relationDegree.putIfAbsent(details.tableName(), 0);
                    }
                } catch (Exception ignored) {}
            }
        }

        int edgeSeq = 1;
        for (TableDetails d : allDetails) {
            for (TableDetails.ForeignKeySchema fk : d.foreignKeys()) {
                if (fk.referencedTable() == null || fk.referencedTable().isBlank()) continue;
                String edgeId = "fk-" + (edgeSeq++) + "-" + d.tableName() + "-" + fk.columnName();
                edges.add(new ErDiagramModel.ErRelationEdge(
                        edgeId,
                        d.tableName(),
                        fk.columnName(),
                        fk.referencedTable(),
                        fk.referencedColumn(),
                        fk.name()
                ));
                relationDegree.merge(d.tableName(), 1, Integer::sum);
                relationDegree.merge(fk.referencedTable(), 1, Integer::sum);
            }
        }

        // Order tables by connectivity (most connected hub tables first) for clean visual clustering
        allDetails.sort(Comparator
                .<TableDetails>comparingInt(t -> relationDegree.getOrDefault(t.tableName(), 0)).reversed()
                .thenComparing(TableDetails::tableName));

        int colsPerRow = Math.max(2, Math.min(4, (int) Math.ceil(Math.sqrt(allDetails.size()))));
        double colSpacing = 430.0;
        double rowSpacing = 350.0;

        List<ErDiagramModel.ErTableNode> nodes = new ArrayList<>();
        for (int i = 0; i < allDetails.size(); i++) {
            TableDetails d = allDetails.get(i);
            int colIdx = i % colsPerRow;
            int rowIdx = i / colsPerRow;
            double x = 40.0 + colIdx * colSpacing;
            double y = 40.0 + rowIdx * rowSpacing;
            nodes.add(new ErDiagramModel.ErTableNode(
                    d.tableName(),
                    d.tableName(),
                    d.tableType(),
                    d.estimatedRows(),
                    x,
                    y,
                    d.columns()
            ));
        }

        return new ErDiagramModel(
                connectionId,
                database != null ? database : endpoint.profile().databaseName(),
                schema != null ? schema : "main",
                nodes,
                edges
        );
    }
}
