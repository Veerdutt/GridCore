package dispatch;

import routing.Order;

/**
 * Runnable worker that consumes assigned orders from OrderTaskQueue and
 * advances them through PICKING -> PACKING -> COMPLETED.
 */
public class PickerWorker implements Runnable {
    private static final long PICKING_DELAY_MS = 2000L;
    private static final long PACKING_DELAY_MS = 1000L;

    private final OrderTaskQueue taskQueue;
    private final OrderManager orderManager;

    public PickerWorker(OrderTaskQueue taskQueue, OrderManager orderManager) {
        this.taskQueue = taskQueue;
        this.orderManager = orderManager;
    }

    @Override
    public void run() {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                Order order = taskQueue.take();
                if (order == null) {
                    break;
                }
                processOrder(order);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void processOrder(Order order) throws InterruptedException {
        String orderId = order.getOrderId();
        String pickerId = order.getAssignedPicker() != null
            ? order.getAssignedPicker().getPickerId()
            : "Unknown";

        orderManager.startPicking(orderId);
        Thread.sleep(PICKING_DELAY_MS);
        orderManager.startPacking(orderId);
        Thread.sleep(PACKING_DELAY_MS);
        orderManager.completeOrder(orderId);
        System.out.println("\n[Worker] Order " + orderId + " completed by " + pickerId + " (picker is now IDLE).");
    }
}
