package io.linkhub.common.enums;

public enum DataSourceType {
    // Relational Databases (Mainstream + Domestic)
    MYSQL(DataSourceCategory.RDBMS, 3306, "MySQL"),
    POSTGRESQL(DataSourceCategory.RDBMS, 5432, "PostgreSQL"),
    SQLITE(DataSourceCategory.RDBMS, 0, "SQLite"),
    ORACLE(DataSourceCategory.RDBMS, 1521, "Oracle"),
    SQLSERVER(DataSourceCategory.RDBMS, 1433, "SQL Server"),
    CLICKHOUSE(DataSourceCategory.RDBMS, 8123, "ClickHouse"),
    DAMENG(DataSourceCategory.RDBMS, 5236, "Dameng DM"),
    OCEANBASE(DataSourceCategory.RDBMS, 2881, "OceanBase"),
    TIDB(DataSourceCategory.RDBMS, 4000, "TiDB"),
    KINGBASE(DataSourceCategory.RDBMS, 54321, "KingbaseES"),

    // NoSQL Databases
    REDIS(DataSourceCategory.NOSQL, 6379, "Redis"),
    MONGODB(DataSourceCategory.NOSQL, 27017, "MongoDB"),
    ELASTICSEARCH(DataSourceCategory.NOSQL, 9200, "Elasticsearch"),

    // Vector Databases
    MILVUS(DataSourceCategory.VECTOR, 19530, "Milvus"),
    QDRANT(DataSourceCategory.VECTOR, 6333, "Qdrant"),
    PGVECTOR(DataSourceCategory.VECTOR, 5432, "PgVector"),

    // Remote Infrastructure
    SSH(DataSourceCategory.SSH, 22, "SSH Server"),

    // Cloud Object Storage
    ALIYUN_OSS(DataSourceCategory.OBJECT_STORAGE, 443, "Aliyun OSS"),
    TENCENT_COS(DataSourceCategory.OBJECT_STORAGE, 443, "Tencent COS");

    private final DataSourceCategory category;
    private final int defaultPort;
    private final String displayName;

    DataSourceType(DataSourceCategory category, int defaultPort, String displayName) {
        this.category = category;
        this.defaultPort = defaultPort;
        this.displayName = displayName;
    }

    public DataSourceCategory getCategory() {
        return category;
    }

    public int getDefaultPort() {
        return defaultPort;
    }

    public String getDisplayName() {
        return displayName;
    }
}
