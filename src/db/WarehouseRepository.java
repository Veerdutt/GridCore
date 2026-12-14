package db;

import dispatch.Picker;
import dispatch.PickerStatus;
import routing.Order;
import routing.OrderStatus;
import routing.RouteOptimizer;
import routing.RouteResult;
import warehouse.Item;
import warehouse.Position;
import warehouse.Warehouse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Simple JDBC repository for persisting items, pickers, orders, and order_items.
 */
public class WarehouseRepository {
    private final Database db;

    public WarehouseRepository(Database db) {
        this.db = db;
    }

    public void seedItems(Collection<Item> items) throws SQLException {
        String sql = """
            INSERT INTO items (item_id, name, symbol, row_pos, col_pos)
            VALUES (?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE
                name = VALUES(name),
                symbol = VALUES(symbol),
                row_pos = VALUES(row_pos),
                col_pos = VALUES(col_pos)
            """;

        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            for (Item item : items) {
                ps.setString(1, item.getItemId());
                ps.setString(2, item.getName());
                ps.setString(3, String.valueOf(item.getSymbol()));
                ps.setInt(4, item.getPosition().row);
                ps.setInt(5, item.getPosition().col);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    public List<Picker> loadOrSeedPickers(List<Picker> defaults) throws SQLException {
        List<Picker> loaded = new ArrayList<>();
        String selectSql = "SELECT picker_id, row_pos, col_pos, status FROM pickers ORDER BY picker_id";

        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(selectSql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String id = rs.getString("picker_id");
                Position pos = new Position(rs.getInt("row_pos"), rs.getInt("col_pos"));
                Picker picker = new Picker(id, pos);
                picker.setStatus(PickerStatus.valueOf(rs.getString("status")));
                loaded.add(picker);
            }
        }

        if (!loaded.isEmpty()) {
            return loaded;
        }

        for (Picker p : defaults) {
            savePicker(p);
        }
        return new ArrayList<>(defaults);
    }

    public void savePicker(Picker picker) throws SQLException {
        String sql = """
            INSERT INTO pickers (picker_id, row_pos, col_pos, status, assigned_order_id)
            VALUES (?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE
                row_pos = VALUES(row_pos),
                col_pos = VALUES(col_pos),
                status = VALUES(status),
                assigned_order_id = VALUES(assigned_order_id)
            """;

        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, picker.getPickerId());
            ps.setInt(2, picker.getCurrentPosition().row);
            ps.setInt(3, picker.getCurrentPosition().col);
            ps.setString(4, picker.getStatus().name());
            if (picker.getAssignedOrder() != null) {
                ps.setString(5, picker.getAssignedOrder().getOrderId());
            } else {
                ps.setNull(5, Types.VARCHAR);
            }
            ps.executeUpdate();
        }
    }

    public void saveOrder(Order order) throws SQLException {
        String upsertOrder = """
            INSERT INTO orders (order_id, assigned_picker_id, status, total_distance)
            VALUES (?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE
                assigned_picker_id = VALUES(assigned_picker_id),
                status = VALUES(status),
                total_distance = VALUES(total_distance)
            """;
        String deleteItems = "DELETE FROM order_items WHERE order_id = ?";
        String insertItem = "INSERT INTO order_items (order_id, item_id, visit_sequence) VALUES (?, ?, ?)";

        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement(upsertOrder)) {
                    ps.setString(1, order.getOrderId());
                    if (order.getAssignedPicker() != null) {
                        ps.setString(2, order.getAssignedPicker().getPickerId());
                    } else {
                        ps.setNull(2, Types.VARCHAR);
                    }
                    ps.setString(3, order.getStatus().name());
                    int distance = order.getPlannedRoute() != null ? order.getPlannedRoute().getTotalDistance() : 0;
                    ps.setInt(4, distance);
                    ps.executeUpdate();
                }

                try (PreparedStatement ps = conn.prepareStatement(deleteItems)) {
                    ps.setString(1, order.getOrderId());
                    ps.executeUpdate();
                }

                List<Item> orderedItems = (order.getPlannedRoute() != null && !order.getPlannedRoute().getVisitingOrder().isEmpty())
                    ? order.getPlannedRoute().getVisitingOrder()
                    : order.getItems();

                try (PreparedStatement ps = conn.prepareStatement(insertItem)) {
                    for (int i = 0; i < orderedItems.size(); i++) {
                        ps.setString(1, order.getOrderId());
                        ps.setString(2, orderedItems.get(i).getItemId());
                        ps.setInt(3, i + 1);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                conn.commit();
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        }
    }

    public void updateOrderStatus(Order order) throws SQLException {
        String sql = "UPDATE orders SET status = ? WHERE order_id = ?";
        try (Connection conn = db.getConnection(); PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, order.getStatus().name());
            ps.setString(2, order.getOrderId());
            ps.executeUpdate();
        }
    }

    public int loadOrders(
        Warehouse warehouse,
        List<Picker> pickers,
        RouteOptimizer routeOptimizer,
        Map<String, Order> activeOut,
        List<Order> completedOut
    ) throws SQLException {
        Map<String, Picker> pickerById = new HashMap<>();
        for (Picker p : pickers) {
            pickerById.put(p.getPickerId(), p);
        }

        Map<String, Item> itemById = new HashMap<>();
        for (Item item : warehouse.getAllItems().values()) {
            itemById.put(item.getItemId(), item);
        }

        String orderSql = "SELECT order_id, assigned_picker_id, status FROM orders ORDER BY created_at, order_id";
        String itemsSql = "SELECT item_id FROM order_items WHERE order_id = ? ORDER BY visit_sequence";
        int totalLoaded = 0;

        try (Connection conn = db.getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(orderSql);
             PreparedStatement itemPs = conn.prepareStatement(itemsSql)) {

            while (rs.next()) {
                String orderId = rs.getString("order_id");
                String pickerId = rs.getString("assigned_picker_id");
                OrderStatus status = OrderStatus.valueOf(rs.getString("status"));

                List<Item> items = new ArrayList<>();
                itemPs.setString(1, orderId);
                try (ResultSet itemRs = itemPs.executeQuery()) {
                    while (itemRs.next()) {
                        Item item = itemById.get(itemRs.getString("item_id"));
                        if (item != null) {
                            items.add(item);
                        }
                    }
                }

                Order order = new Order(orderId, items);
                order.setStatus(status);
                Picker picker = pickerId != null ? pickerById.get(pickerId) : null;
                order.setAssignedPicker(picker);

                if (status == OrderStatus.COMPLETED) {
                    completedOut.add(order);
                } else {
                    if (picker != null && !items.isEmpty() && routeOptimizer != null) {
                        RouteResult route = routeOptimizer.optimizeRoute(picker.getCurrentPosition(), items);
                        order.setPlannedRoute(route);
                    }
                    activeOut.put(orderId, order);
                    if (picker != null) {
                        picker.setAssignedOrder(order);
                    }
                }
                totalLoaded++;
            }
        }
        return totalLoaded;
    }

    public int getNextNumericOrderId(int defaultStart) throws SQLException {
        String sql = "SELECT order_id FROM orders";
        int maxId = defaultStart - 1;
        try (Connection conn = db.getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                try {
                    int val = Integer.parseInt(rs.getString("order_id"));
                    if (val > maxId) {
                        maxId = val;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return maxId + 1;
    }

    public void printOrderHistory() throws SQLException {
        String sql = """
            SELECT o.order_id, o.assigned_picker_id, o.status, o.total_distance,
                   GROUP_CONCAT(i.name ORDER BY oi.visit_sequence SEPARATOR ', ') AS item_list
            FROM orders o
            LEFT JOIN order_items oi ON o.order_id = oi.order_id
            LEFT JOIN items i ON oi.item_id = i.item_id
            GROUP BY o.order_id, o.assigned_picker_id, o.status, o.total_distance, o.created_at
            ORDER BY o.created_at, o.order_id
            """;

        System.out.println("----------------------------------------------------------------------------------");
        System.out.printf("%-8s | %-10s | %-10s | %-8s | %s%n", "ORDER", "PICKER", "STATUS", "STEPS", "ITEMS");
        System.out.println("----------------------------------------------------------------------------------");
        try (Connection conn = db.getConnection();
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            boolean any = false;
            while (rs.next()) {
                any = true;
                System.out.printf("%-8s | %-10s | %-10s | %-8d | %s%n",
                    rs.getString("order_id"),
                    rs.getString("assigned_picker_id") != null ? rs.getString("assigned_picker_id") : "None",
                    rs.getString("status"),
                    rs.getInt("total_distance"),
                    rs.getString("item_list") != null ? rs.getString("item_list") : "-"
                );
            }
            if (!any) {
                System.out.println("  (no orders in database)");
            }
        }
        System.out.println("----------------------------------------------------------------------------------");
    }
}
