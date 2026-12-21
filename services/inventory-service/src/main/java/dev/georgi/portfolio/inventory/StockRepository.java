package dev.georgi.portfolio.inventory;

import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class StockRepository {
    private final JdbcTemplate jdbcTemplate;

    StockRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    Optional<Integer> reserve(String sku, int quantity) {
        int changed = jdbcTemplate.update("""
                UPDATE stock
                SET available_quantity = available_quantity - ?
                WHERE sku = ? AND available_quantity >= ?
                """, quantity, sku, quantity);
        if (changed == 0) {
            return Optional.empty();
        }
        return Optional.ofNullable(jdbcTemplate.queryForObject(
                "SELECT available_quantity FROM stock WHERE sku = ?", Integer.class, sku));
    }
}
