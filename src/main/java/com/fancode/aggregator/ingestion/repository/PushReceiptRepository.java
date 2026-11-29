package com.fancode.aggregator.ingestion.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class PushReceiptRepository {
    private final JdbcClient jdbc;

    public PushReceiptRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean insertIfAbsent(String provider, String deliveryId, String matchId, String digest) {
        return jdbc.sql("""
                INSERT INTO push_receipt (provider, delivery_id, match_id, facts_digest)
                VALUES (:provider, :deliveryId, :matchId, :digest)
                ON CONFLICT (provider, delivery_id) DO NOTHING
                """).param("provider", provider).param("deliveryId", deliveryId)
                .param("matchId", matchId).param("digest", digest).update() > 0;
    }

    public Optional<PushReceipt> find(String provider, String deliveryId) {
        return jdbc.sql("""
                SELECT match_id, facts_digest FROM push_receipt
                WHERE provider = :provider AND delivery_id = :deliveryId
                """).param("provider", provider).param("deliveryId", deliveryId)
                .query((rs, row) -> new PushReceipt(rs.getString("match_id"), rs.getString("facts_digest")))
                .optional();
    }
}
