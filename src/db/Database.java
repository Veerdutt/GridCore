package db;

import java.io.FileInputStream;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

/**
 * Simple JDBC connection helper and schema initializer for MySQL.
 */
public class Database {
    private static final String DEFAULT_URL =
        "jdbc:mysql://localhost:3306/gridcore?createDatabaseIfNotExist=true&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
    private static final String DEFAULT_USER = "root";
    private static final String DEFAULT_PASSWORD = "dbms";

    private final String url;
    private final String user;
    private final String password;

    public Database() {
        Properties props = new Properties();
        try (FileInputStream fis = new FileInputStream("db.properties")) {
            props.load(fis);
        } catch (IOException ignored) {
            // Fall back to environment variables or defaults
        }

        this.url = resolve("GRIDCORE_DB_URL", props.getProperty("db.url"), DEFAULT_URL);
        this.user = resolve("GRIDCORE_DB_USER", props.getProperty("db.user"), DEFAULT_USER);
        this.password = resolve("GRIDCORE_DB_PASSWORD", props.getProperty("db.password"), DEFAULT_PASSWORD);
    }

    private static String resolve(String envKey, String propVal, String fallback) {
        String env = System.getenv(envKey);
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        if (propVal != null && !propVal.isBlank()) {
            return propVal.trim();
        }
        return fallback;
    }

    public Connection getConnection() throws SQLException {
        return DriverManager.getConnection(url, user, password);
    }

    public void initSchema() throws SQLException {
        String createItems = """
            CREATE TABLE IF NOT EXISTS items (
                item_id VARCHAR(32) PRIMARY KEY,
                name VARCHAR(64) NOT NULL UNIQUE,
                symbol CHAR(1) NOT NULL,
                row_pos INT NOT NULL,
                col_pos INT NOT NULL
            )
            """;

        String createPickers = """
            CREATE TABLE IF NOT EXISTS pickers (
                picker_id VARCHAR(32) PRIMARY KEY,
                row_pos INT NOT NULL,
                col_pos INT NOT NULL,
                status VARCHAR(16) NOT NULL,
                assigned_order_id VARCHAR(32) NULL
            )
            """;

        String createOrders = """
            CREATE TABLE IF NOT EXISTS orders (
                order_id VARCHAR(32) PRIMARY KEY,
                assigned_picker_id VARCHAR(32) NULL,
                status VARCHAR(16) NOT NULL,
                total_distance INT NOT NULL DEFAULT 0,
                created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
                CONSTRAINT fk_orders_picker
                    FOREIGN KEY (assigned_picker_id) REFERENCES pickers(picker_id)
                    ON DELETE SET NULL
            )
            """;

        String createOrderItems = """
            CREATE TABLE IF NOT EXISTS order_items (
                id INT AUTO_INCREMENT PRIMARY KEY,
                order_id VARCHAR(32) NOT NULL,
                item_id VARCHAR(32) NOT NULL,
                visit_sequence INT NOT NULL,
                CONSTRAINT fk_order_items_order
                    FOREIGN KEY (order_id) REFERENCES orders(order_id)
                    ON DELETE CASCADE,
                CONSTRAINT fk_order_items_item
                    FOREIGN KEY (item_id) REFERENCES items(item_id)
                    ON DELETE RESTRICT
            )
            """;

        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute(createItems);
            stmt.execute(createPickers);
            stmt.execute(createOrders);
            stmt.execute(createOrderItems);
        }
    }
}
