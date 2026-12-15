package dispatch;

import routing.Order;
import java.util.LinkedList;
import java.util.Queue;

/**
 * Thread-safe producer-consumer queue for order tasks using wait/notifyAll.
 */
public class OrderTaskQueue {
    private final Queue<Order> queue;
    private boolean shutDown;

    public OrderTaskQueue() {
        this.queue = new LinkedList<>();
        this.shutDown = false;
    }

    public synchronized void enqueue(Order order) {
        if (shutDown || order == null) {
            return;
        }
        queue.offer(order);
        notifyAll();
    }

    public synchronized Order take() throws InterruptedException {
        while (queue.isEmpty() && !shutDown) {
            wait();
        }
        if (shutDown) {
            return null;
        }
        return queue.poll();
    }

    public synchronized void shutdown() {
        shutDown = true;
        notifyAll();
    }
}
