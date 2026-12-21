package dev.georgi.portfolio.inventory;

import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class StockRepository {
    private final JdbcTemplate jdbcTemplate;

    StockRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    Optional<Integer> reserve(String reservationId, String sku, int quantity) {
        jdbcTemplate.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {}, reservationId);
        var previous = jdbcTemplate.query("SELECT sku, quantity, reserved, remaining_quantity FROM reservation WHERE id = ?",
                (rs, row) -> new Reservation(rs.getString(1), rs.getInt(2), rs.getBoolean(3), (Integer) rs.getObject(4)), reservationId);
        if (!previous.isEmpty()) {
            var reservation = previous.get(0);
            if (!reservation.sku().equals(sku) || reservation.quantity() != quantity) {
                throw new IllegalArgumentException("Reservation ID already used for a different request");
            }
            return reservation.reserved() ? Optional.of(reservation.remaining()) : Optional.empty();
        }
        int changed = jdbcTemplate.update("""
                UPDATE stock
                SET available_quantity = available_quantity - ?
                WHERE sku = ? AND available_quantity >= ?
                """, quantity, sku, quantity);
        if (changed == 0) {
            jdbcTemplate.update("INSERT INTO reservation (id, sku, quantity, reserved) VALUES (?, ?, ?, false)", reservationId, sku, quantity);
            return Optional.empty();
        }
        Integer remaining = jdbcTemplate.queryForObject("SELECT available_quantity FROM stock WHERE sku = ?", Integer.class, sku);
        jdbcTemplate.update("INSERT INTO reservation (id, sku, quantity, reserved, remaining_quantity) VALUES (?, ?, ?, true, ?)", reservationId, sku, quantity, remaining);
        return Optional.of(remaining);
    }

    private record Reservation(String sku, int quantity, boolean reserved, Integer remaining) {}
}
