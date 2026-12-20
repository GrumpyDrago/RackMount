package dev.rackmount.world;

import dev.rackmount.core.storage.NetworkStorage;
import dev.rackmount.core.storage.StorageTransaction;

/** One-key storage transactions for the network thread (DESIGN.md §8.3). */
final class StorageOps {

    private StorageOps() {
    }

    /** Stores as much of {@code amount} as fits; returns how much was stored. */
    static <K> long insertUpTo(NetworkStorage<K> storage, K key, long amount) {
        if (amount <= 0) {
            return 0;
        }
        StorageTransaction<K> tx = storage.begin();
        long moved = tx.reserveInsertUpTo(key, amount).commit();
        tx.commit();
        return moved;
    }

    /** Takes up to {@code amount}; returns how much was taken. */
    static <K> long extractUpTo(NetworkStorage<K> storage, K key, long amount) {
        if (amount <= 0) {
            return 0;
        }
        StorageTransaction<K> tx = storage.begin();
        long moved = tx.reserveExtractUpTo(key, amount).commit();
        tx.commit();
        return moved;
    }
}
