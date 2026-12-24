package io.linkhub.core;

import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.exception.LinkHubException;
import io.linkhub.spi.DataSourceDriver;
import io.linkhub.spi.NoSqlDriver;
import io.linkhub.spi.ObjectStorageDriver;
import io.linkhub.spi.RdbmsDriver;
import io.linkhub.spi.SshDriver;
import io.linkhub.spi.VectorDriver;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class DriverRegistry {

    private final Map<DataSourceType, DataSourceDriver> drivers = new EnumMap<>(DataSourceType.class);

    public DriverRegistry(List<DataSourceDriver> allDrivers) {
        for (DataSourceDriver driver : allDrivers) {
            for (DataSourceType type : driver.supportedTypes()) {
                drivers.put(type, driver);
            }
        }
    }

    public Set<DataSourceType> registeredTypes() {
        return Set.copyOf(drivers.keySet());
    }

    public DataSourceDriver getDriver(DataSourceType type) {
        DataSourceDriver driver = drivers.get(type);
        if (driver == null) {
            throw new LinkHubException("DRIVER_NOT_INSTALLED",
                    "Driver for " + type.getDisplayName() + " is not installed.");
        }
        return driver;
    }

    public RdbmsDriver getRdbmsDriver(DataSourceType type) {
        if (getDriver(type) instanceof RdbmsDriver rdbms) {
            return rdbms;
        }
        throw new LinkHubException("INVALID_DRIVER_TYPE", type + " is not an RDBMS driver");
    }

    public NoSqlDriver getNoSqlDriver(DataSourceType type) {
        if (getDriver(type) instanceof NoSqlDriver nosql) {
            return nosql;
        }
        throw new LinkHubException("INVALID_DRIVER_TYPE", type + " is not a NoSQL driver");
    }

    public VectorDriver getVectorDriver(DataSourceType type) {
        if (getDriver(type) instanceof VectorDriver vector) {
            return vector;
        }
        throw new LinkHubException("INVALID_DRIVER_TYPE", type + " is not a Vector driver");
    }

    public ObjectStorageDriver getObjectStorageDriver(DataSourceType type) {
        if (getDriver(type) instanceof ObjectStorageDriver storage) {
            return storage;
        }
        throw new LinkHubException("INVALID_DRIVER_TYPE", type + " is not an Object Storage driver");
    }

    public SshDriver getSshDriver() {
        return (SshDriver) getDriver(DataSourceType.SSH);
    }

    public void closeAllForConnection(String connectionId) {
        for (DataSourceDriver driver : drivers.values()) {
            try {
                driver.closeConnection(connectionId);
            } catch (Exception ignored) {}
        }
    }
}
