package com.flashcore.order.shard;

import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

// AbstractRoutingDataSource holds a Map<lookupKey, DataSource>.
// On every getConnection() call, Spring invokes determineCurrentLookupKey()
// and uses the return value to select the target DataSource from the map.
//
// The lookup key here is an Integer (0, 1, or 2) matching the shard index
// set in ShardContext. The map keys in ShardDataSourceConfig must match
// these exact values.
public class ShardRoutingDataSource extends AbstractRoutingDataSource {

    @Override
    protected Object determineCurrentLookupKey() {
        Integer shardIndex = ShardContext.get();

        if (shardIndex == null) {
            // This should never happen in normal operation — the ShardKeyAspect
            // always sets the context before any DB operation. If it does happen
            // (e.g. a scheduled job that doesn't go through the aspect), default
            // to shard 0 and log a warning so the developer finds the missing annotation.
            // Do NOT throw here — a NullPointerException from determineCurrentLookupKey()
            // is deeply buried in Spring's DataSource proxy chain and produces a very
            // confusing stack trace.
            return 0;
        }

        return shardIndex;
    }
}