package dispatch;

import db.WarehouseRepository;
import warehouse.Position;
import warehouse.Warehouse;
import routing.Order;
import routing.OrderStatus;
import routing.RouteOptimizer;
import routing.RouteResult;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class OrderManager {
    private final PickerDispatcher dispatcher;
    private final RouteOptimizer routeOptimizer;
    private final WarehouseRepository repository;
    private final Map<String, Order> activeOrders;
    private final List<Order> completedOrders;
    private final ExecutorService executor;

    public OrderManager(PickerDispatcher dispatcher, RouteOptimizer routeOptimizer) {
        this(dispatcher, routeOptimizer, null);
    }

    public OrderManager(PickerDispatcher dispatcher, RouteOptimizer routeOptimizer, WarehouseRepository repository) {
        this.dispatcher = dispatcher;
        this.routeOptimizer = routeOptimizer;
        this.repository = repository;
        this.activeOrders = new ConcurrentHashMap<>();
        this.completedOrders = Collections.synchronizedList(new ArrayList<>());
        this.executor = Executors.newFixedThreadPool(3);
    }

    public int loadPersistedOrders(Warehouse warehouse, List<Picker> pickers) {
        if (repository == null) {
            return 0;
        }
        try {
            return repository.loadOrders(warehouse, pickers, routeOptimizer, activeOrders, completedOrders);
        } catch (SQLException e) {
            System.out.println("[DB Warning] Could not load orders: " + e.getMessage());
            return 0;
        }
    }

    public synchronized boolean submitOrder(Order order) {
        if (order == null || order.getItems().isEmpty()) {
            return false;
        }
        if (activeOrders.containsKey(order.getOrderId())) {
            System.out.println("Order " + order.getOrderId() + ": Order ID is already active.");
            return false;
        }

        Position firstTarget = order.getItems().get(0).getPosition();
        Picker selected = dispatcher.findNearestIdlePicker(firstTarget);

        if (selected == null) {
            System.out.println("Order " + order.getOrderId() + ": No IDLE picker available.");
            return false;
        }

        RouteResult route = routeOptimizer.optimizeRoute(selected.getCurrentPosition(), order.getItems());
        if (!route.isComplete()) {
            System.out.println("Order " + order.getOrderId() + ": One or more items are unreachable.");
            return false;
        }
        order.setPlannedRoute(route);
        order.setAssignedPicker(selected);
        order.setStatus(OrderStatus.ASSIGNED);

        selected.setAssignedOrder(order);
        activeOrders.put(order.getOrderId(), order);
        persistOrderAndPicker(order, selected, true);
        executor.submit(() -> processOrderAsync(order.getOrderId(), selected.getPickerId()));
        return true;
    }

    public synchronized void startPicking(String orderId) {
        Order order = activeOrders.get(orderId);
        if (order == null) {
            System.out.println("Order " + orderId + " not found in active orders.");
            return;
        }
        if (order.getStatus() != OrderStatus.ASSIGNED) {
            System.out.println("Order " + orderId + " cannot start picking from state " + order.getStatus() + ".");
            return;
        }
        order.setStatus(OrderStatus.PICKING);
        if (order.getAssignedPicker() != null) {
            order.getAssignedPicker().setStatus(PickerStatus.PICKING);
        }
        persistOrderAndPicker(order, order.getAssignedPicker(), false);
    }

    public synchronized void startPacking(String orderId) {
        Order order = activeOrders.get(orderId);
        if (order == null) {
            System.out.println("Order " + orderId + " not found in active orders.");
            return;
        }
        if (order.getStatus() != OrderStatus.PICKING) {
            System.out.println("Order " + orderId + " cannot start packing from state " + order.getStatus() + ".");
            return;
        }
        order.setStatus(OrderStatus.PACKING);
        if (order.getAssignedPicker() != null) {
            order.getAssignedPicker().setStatus(PickerStatus.PACKING);
            if (order.getPlannedRoute() != null && !order.getPlannedRoute().getFullRoute().isEmpty()) {
                List<Position> full = order.getPlannedRoute().getFullRoute();
                order.getAssignedPicker().setCurrentPosition(full.get(full.size() - 1));
            }
        }
        persistOrderAndPicker(order, order.getAssignedPicker(), false);
    }

    public synchronized void completeOrder(String orderId) {
        Order order = activeOrders.get(orderId);
        if (order == null) {
            System.out.println("Order " + orderId + " not found in active orders.");
            return;
        }
        if (order.getStatus() != OrderStatus.PACKING) {
            System.out.println("Order " + orderId + " cannot complete from state " + order.getStatus() + " (must be PACKING).");
            return;
        }
        activeOrders.remove(orderId);
        order.setStatus(OrderStatus.COMPLETED);
        completedOrders.add(order);

        Picker picker = order.getAssignedPicker();
        if (picker != null) {
            picker.setStatus(PickerStatus.IDLE);
            picker.setAssignedOrder(null);
        }
        persistOrderAndPicker(order, picker, false);
    }

    public List<Order> getCompletedOrders() {
        synchronized (completedOrders) {
            return Collections.unmodifiableList(new ArrayList<>(completedOrders));
        }
    }

    public void shutdown() {
        executor.shutdownNow();
    }

    private void processOrderAsync(String orderId, String pickerId) {
        try {
            startPicking(orderId);
            Thread.sleep(2000);
            startPacking(orderId);
            Thread.sleep(1000);
            completeOrder(orderId);
            System.out.println("\n[Worker] Order " + orderId + " completed by " + pickerId + " (picker is now IDLE).");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void persistOrderAndPicker(Order order, Picker picker, boolean isNewOrder) {
        if (repository == null) {
            return;
        }
        try {
            if (isNewOrder) {
                repository.saveOrder(order);
            } else {
                repository.updateOrderStatus(order);
            }
            if (picker != null) {
                repository.savePicker(picker);
            }
        } catch (SQLException e) {
            System.out.println("[DB Warning] Failed to persist state: " + e.getMessage());
        }
    }
}
