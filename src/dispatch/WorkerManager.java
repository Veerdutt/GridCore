package dispatch;

import routing.Order;
import java.util.ArrayList;
import java.util.List;

/**
 * Manages a fixed set of Core Java worker Threads running PickerWorker tasks.
 */
public class WorkerManager {
    private static final long SHUTDOWN_JOIN_TIMEOUT_MS = 1000L;

    private final int workerCount;
    private final OrderManager orderManager;
    private final OrderTaskQueue taskQueue;
    private final List<Thread> workerThreads;
    private boolean started;
    private boolean shutDown;

    public WorkerManager(int workerCount, OrderManager orderManager) {
        this.workerCount = workerCount;
        this.orderManager = orderManager;
        this.taskQueue = new OrderTaskQueue();
        this.workerThreads = new ArrayList<>();
    }

    public synchronized void submit(Order order) {
        if (shutDown) {
            return;
        }
        if (!started) {
            startWorkers();
        }
        taskQueue.enqueue(order);
    }

    private void startWorkers() {
        started = true;
        for (int i = 1; i <= workerCount; i++) {
            PickerWorker worker = new PickerWorker(taskQueue, orderManager);
            Thread thread = new Thread(worker, "OrderWorker-" + i);
            thread.start();
            workerThreads.add(thread);
        }
    }

    public synchronized void shutdownAll() {
        shutDown = true;
        taskQueue.shutdown();
        for (Thread thread : workerThreads) {
            thread.interrupt();
        }
        for (Thread thread : workerThreads) {
            try {
                thread.join(SHUTDOWN_JOIN_TIMEOUT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }
}
