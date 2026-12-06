package org.fileterritory.android;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

final class TransferBatch {
    interface Action<T> { void transfer(int index, T item) throws Exception; }
    record Result<T>(int completed, int failed, int pending, List<T> remaining) {}

    static <T> Result<T> run(List<T> items, BooleanSupplier cancelled, Action<T> action) {
        var remaining = new ArrayList<T>();
        int completed = 0, failed = 0, index = 0;
        for (; index < items.size() && !stopped(cancelled); index++) {
            T item = items.get(index);
            try {
                action.transfer(index, item);
                completed++;
            } catch (Exception failure) {
                if (stopped(cancelled)) break;
                failed++;
                remaining.add(item);
            }
        }
        remaining.addAll(items.subList(index, items.size()));
        return new Result<>(completed, failed, items.size() - index, List.copyOf(remaining));
    }

    private static boolean stopped(BooleanSupplier cancelled) {
        return cancelled.getAsBoolean() || Thread.currentThread().isInterrupted();
    }

    private TransferBatch() {}
}
