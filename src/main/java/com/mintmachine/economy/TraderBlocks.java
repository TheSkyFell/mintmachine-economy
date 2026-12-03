package com.mintmachine.economy;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Finds the villager kept inside an Easy Villagers trader or auto trader block entity. The methods are looked up once
 * per block entity class; any other block entity is remembered as having none.
 */
final class TraderBlocks {
    private TraderBlocks() {}

    /** A trader block's getVillagerEntity, and its saveVillagerEntity if it has one (else null). */
    record Access(Method villager, Method save) {}

    private static final Map<Class<?>, Optional<Access>> CACHE = new ConcurrentHashMap<>();

    /** The trader block methods of a block entity class, or empty if it has none. Never throws. */
    static Optional<Access> of(Class<?> type) {
        return CACHE.computeIfAbsent(type, TraderBlocks::find);
    }

    // Looking up a public method loads every type named in the class's public method signatures. On a dedicated
    // server, a block entity that names a client-only type there (a PoseStack in a drawing method, say) makes the
    // lookup throw instead. Such a block is not a trader block, so it is treated like any other block without one.
    private static Optional<Access> find(Class<?> type) {
        try {
            Method get = type.getMethod("getVillagerEntity");
            Method save = null;
            try {
                save = type.getMethod("saveVillagerEntity");
            } catch (NoSuchMethodException ignored) {
                // optional
            }
            return Optional.of(new Access(get, save));
        } catch (NoSuchMethodException | RuntimeException | LinkageError e) {
            return Optional.empty();
        }
    }
}
