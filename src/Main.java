import db.Database;
import db.WarehouseRepository;
import warehouse.Item;
import warehouse.Position;
import warehouse.Warehouse;
import dispatch.OrderManager;
import dispatch.Picker;
import dispatch.PickerDispatcher;
import routing.Order;
import routing.RouteOptimizer;
import routing.RouteResult;
import pathfinding.PathFinder;
import pathfinding.PathResult;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

public class Main {
    public static void main(String[] args) {
        Warehouse warehouse = new Warehouse();
        PathFinder pathFinder = new PathFinder(warehouse);
        RouteOptimizer routeOptimizer = new RouteOptimizer(pathFinder);

        List<Picker> defaultPickers = new ArrayList<>();
        defaultPickers.add(new Picker("Picker-1", warehouse.getPickerInitialPosition())); // (2,0)
        defaultPickers.add(new Picker("Picker-2", new Position(5, 5)));
        defaultPickers.add(new Picker("Picker-3", new Position(8, 2)));

        WarehouseRepository repository = initRepository();
        List<Picker> pickers = defaultPickers;
        if (repository != null) {
            try {
                repository.seedItems(warehouse.getAllItems().values());
                pickers = repository.loadOrSeedPickers(defaultPickers);
            } catch (SQLException e) {
                System.out.println("[DB Warning] Could not load/seed warehouse data: " + e.getMessage());
                repository = null;
            }
        }

        PickerDispatcher dispatcher = new PickerDispatcher(pickers, pathFinder);
        OrderManager orderManager = new OrderManager(dispatcher, routeOptimizer, repository);
        int loadedOrders = orderManager.loadPersistedOrders(warehouse, pickers);

        System.out.println("==================================================================");
        System.out.println("   VIRTUAL WAREHOUSE & MULTI-AGENT PICKER SYSTEM");
        System.out.println("==================================================================");
        System.out.println("[DB] Loaded " + loadedOrders + " persisted order(s) and " + pickers.size() + " picker(s).");
        printPickersTable(pickers);

        try {
            runInteractiveMenu(warehouse, pathFinder, pickers, orderManager, repository);
        } finally {
            orderManager.shutdown();
        }
    }

    private static WarehouseRepository initRepository() {
        try {
            Database db = new Database();
            db.initSchema();
            System.out.println("[DB] Connected to MySQL (schema ready).");
            return new WarehouseRepository(db);
        } catch (SQLException e) {
            System.out.println("[DB Warning] MySQL unavailable (" + e.getMessage() + "). Running in memory-only mode.");
            System.out.println("             Check db.properties and ensure MySQL Server is running.");
            return null;
        }
    }

    private static void runInteractiveMenu(
        Warehouse warehouse,
        PathFinder pathFinder,
        List<Picker> pickers,
        OrderManager orderManager,
        WarehouseRepository repository
    ) {
        try (Scanner scanner = new Scanner(System.in)) {
            int nextOrderNum = 101;
            if (repository != null) {
                try {
                    nextOrderNum = repository.getNextNumericOrderId(101);
                } catch (SQLException ignored) {
                }
            }

            while (true) {
                System.out.println("\n==================================================================");
                System.out.println("   INTERACTIVE MENU");
                System.out.println("==================================================================");
                System.out.println("  1. View Warehouse Map");
                System.out.println("  2. View Pickers Status");
                System.out.println("  3. Find BFS Shortest Path");
                System.out.println("  4. Create & Dispatch New Order");
                System.out.println("  5. Advance Order State (Pick / Pack / Complete)");
                System.out.println("  6. View Persisted Orders (MySQL)");
                System.out.println("  0. Exit");
                System.out.println("------------------------------------------------------------------");
                System.out.print("Choose option: ");

                if (!scanner.hasNextLine()) {
                    break;
                }
                String choice = scanner.nextLine().trim();
                if ("0".equals(choice)) {
                    System.out.println("Exiting...");
                    break;
                }

                switch (choice) {
                    case "1":
                        warehouse.printMap();
                        break;
                    case "2":
                        printPickersTable(pickers);
                        break;
                    case "3":
                        try {
                            System.out.print("Enter start row col (e.g. 2 0): ");
                            if (!scanner.hasNextLine()) break;
                            String[] s = scanner.nextLine().trim().split("\\s+");
                            System.out.print("Enter dest row col (e.g. 9 6): ");
                            if (!scanner.hasNextLine()) break;
                            String[] d = scanner.nextLine().trim().split("\\s+");
                            Position start = new Position(Integer.parseInt(s[0]), Integer.parseInt(s[1]));
                            Position dest = new Position(Integer.parseInt(d[0]), Integer.parseInt(d[1]));
                            PathResult res = pathFinder.findShortestPath(start, dest);
                            System.out.println("Reachable : " + res.isReachable() + " | Distance: " + res.getDistance() + " steps");
                            if (res.isReachable()) {
                                System.out.println("Path      : " + formatPath(res.getPath()));
                                warehouse.printMapWithRoute(res.getPath(), start, dest);
                            }
                        } catch (Exception e) {
                            System.out.println("Invalid coordinates.");
                        }
                        break;
                    case "4":
                        System.out.println("Available items: Milk, Bread, Apple, Rice, Juice");
                        System.out.print("Enter comma-separated item names: ");
                        if (!scanner.hasNextLine()) break;
                        String[] names = scanner.nextLine().split(",");
                        List<Item> orderItems = new ArrayList<>();
                        for (String name : names) {
                            Item item = warehouse.getItem(name.trim());
                            if (item != null) {
                                orderItems.add(item);
                            } else if (!name.trim().isEmpty()) {
                                System.out.println("Unknown item skipped: " + name.trim());
                            }
                        }
                        if (orderItems.isEmpty()) {
                            System.out.println("No valid items entered.");
                            break;
                        }
                        String orderId = String.valueOf(nextOrderNum);
                        Order newOrder = new Order(orderId, orderItems);
                        if (orderManager.submitOrder(newOrder)) {
                            nextOrderNum++;
                            printOrderRouteSummary(newOrder);
                            printOrderMapRoute(warehouse, newOrder);
                            printTimingReport(newOrder);
                        }
                        break;
                    case "5":
                        System.out.print("Enter Order ID: ");
                        if (!scanner.hasNextLine()) break;
                        String id = scanner.nextLine().trim();
                        System.out.print("Action (pick / pack / complete): ");
                        if (!scanner.hasNextLine()) break;
                        String action = scanner.nextLine().trim().toLowerCase();
                        if ("pick".equals(action)) {
                            orderManager.startPicking(id);
                        } else if ("pack".equals(action)) {
                            orderManager.startPacking(id);
                        } else if ("complete".equals(action)) {
                            orderManager.completeOrder(id);
                        } else {
                            System.out.println("Unknown action.");
                        }
                        printPickersTable(pickers);
                        break;
                    case "6":
                        if (repository == null) {
                            System.out.println("[DB] Not connected to MySQL.");
                        } else {
                            try {
                                repository.printOrderHistory();
                            } catch (SQLException e) {
                                System.out.println("[DB Error] " + e.getMessage());
                            }
                        }
                        break;
                    default:
                        System.out.println("Invalid option.");
                }
            }
        }
    }

    private static void printPickersTable(List<Picker> pickers) {
        System.out.println("------------------------------------------------------------------");
        System.out.printf("%-10s | %-15s | %-12s | %-10s%n", "PICKER ID", "POSITION", "STATE", "ORDER ID");
        System.out.println("------------------------------------------------------------------");
        for (Picker p : pickers) {
            String orderId = p.getAssignedOrder() != null ? p.getAssignedOrder().getOrderId() : "None";
            System.out.printf("%-10s | %-15s | %-12s | %-10s%n",
                p.getPickerId(),
                p.getCurrentPosition(),
                p.getStatus(),
                orderId
            );
        }
        System.out.println("------------------------------------------------------------------");
    }

    private static String formatPath(List<Position> path) {
        if (path == null || path.isEmpty()) {
            return "(empty)";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < path.size(); i++) {
            if (i > 0) sb.append(" -> ");
            sb.append(path.get(i));
        }
        return sb.toString();
    }

    private static void printOrderRouteSummary(Order order) {
        RouteResult route = order.getPlannedRoute();
        List<RouteResult.Segment> segments = route.getSegments();
        System.out.println(">> Picker Assigned: " + order.getAssignedPicker().getPickerId()
            + " at position " + order.getAssignedPicker().getCurrentPosition());
        System.out.print(">> Visiting Order : ");
        for (int i = 0; i < route.getVisitingOrder().size(); i++) {
            if (i > 0) System.out.print(" -> ");
            System.out.print(route.getVisitingOrder().get(i).getName());
        }
        System.out.println();

        System.out.println("\n----------------- GREEDY MULTI-STOP ROUTE BREAKDOWN -----------------");
        for (int i = 0; i < segments.size(); i++) {
            RouteResult.Segment seg = segments.get(i);
            System.out.printf("  [Leg %d/%d] %s -> %s (%d %s)%n",
                i + 1,
                segments.size(),
                seg.fromLabel,
                seg.toLabel,
                seg.distance,
                seg.distance == 1 ? "step" : "steps"
            );
            System.out.println("             Path: " + formatPath(seg.path));
        }
        System.out.println("  Total Movement Steps across all " + route.getVisitingOrder().size()
            + " items: " + route.getTotalDistance() + " steps");
        System.out.println("--------------------------------------------------------------------");
    }

    private static void printOrderMapRoute(Warehouse warehouse, Order order) {
        List<Position> fullRoute = order.getPlannedRoute().getFullRoute();
        Position startPos = fullRoute.isEmpty() ? order.getAssignedPicker().getCurrentPosition() : fullRoute.get(0);
        Position endPos = fullRoute.isEmpty() ? startPos : fullRoute.get(fullRoute.size() - 1);
        warehouse.printMapWithRoute(fullRoute, startPos, endPos);
    }

    private static void printTimingReport(Order order) {
        int steps = order.getPlannedRoute().getTotalDistance();
        int secondsPerStep = 3;
        int totalSeconds = steps * secondsPerStep;
        int minutes = totalSeconds / 60;
        int remSeconds = totalSeconds % 60;
        int slaTargetSeconds = 600;
        boolean withinSla = totalSeconds <= slaTargetSeconds;

        System.out.println("\n----------------- ROUTE EXECUTION & TIMING REPORT -----------------");
        System.out.println("Order ID               : " + order.getOrderId());
        System.out.println("Assigned Picker        : " + order.getAssignedPicker().getPickerId());
        System.out.println("Total Movement Steps   : " + steps + " steps");
        System.out.println("Travel Time Formula    : " + steps + " steps x " + secondsPerStep + "s/step");
        System.out.printf("Estimated Picking Time : %d seconds (%dm %02ds)%n", totalSeconds, minutes, remSeconds);
        System.out.println("10-Minute SLA Target   : " + slaTargetSeconds + " seconds (600s)");
        System.out.println("SLA Performance Check  : " + (withinSla ? "[WITHIN TARGET]" : "[EXCEEDS TARGET]"));
        System.out.println("--------------------------------------------------------------------");
    }
}
