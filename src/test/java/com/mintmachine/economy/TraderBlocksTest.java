package com.mintmachine.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Optional;

import org.junit.jupiter.api.Test;

class TraderBlocksTest {
    /** Stands in for a client-only class such as PoseStack. */
    static class ClientOnly {}

    /** Stands in for a block entity with a drawing method that names a client-only type. */
    public static class DrawingBlock {
        public void draw(ClientOnly pose) {}
    }

    public static class Trader {
        public Object getVillagerEntity() {
            return null;
        }

        public void saveVillagerEntity() {}
    }

    public static class TraderWithoutSave {
        public Object getVillagerEntity() {
            return null;
        }
    }

    public static class Plain {}

    @Test
    void findsTraderMethods() {
        TraderBlocks.Access access = TraderBlocks.of(Trader.class).orElseThrow();
        assertEquals("getVillagerEntity", access.villager().getName());
        assertNotNull(access.save());

        TraderBlocks.Access noSave = TraderBlocks.of(TraderWithoutSave.class).orElseThrow();
        assertEquals("getVillagerEntity", noSave.villager().getName());
        assertNull(noSave.save());
    }

    @Test
    void otherBlocksHaveNone() {
        assertTrue(TraderBlocks.of(Plain.class).isEmpty());
    }

    // NeoForge refuses to load a client-only class on a dedicated server by throwing a RuntimeException
    @Test
    void clientOnlyTypeRefusedWithRuntimeException() {
        Class<?> block = withoutClientOnly(true);
        assertThrows(RuntimeException.class, () -> block.getMethod("getVillagerEntity"));
        assertNoneAndRemembered(block);
    }

    // A type that is simply missing gives a NoClassDefFoundError instead
    @Test
    void clientOnlyTypeMissing() {
        Class<?> block = withoutClientOnly(false);
        assertThrows(NoClassDefFoundError.class, () -> block.getMethod("getVillagerEntity"));
        assertNoneAndRemembered(block);
    }

    private static void assertNoneAndRemembered(Class<?> block) {
        Optional<TraderBlocks.Access> first = TraderBlocks.of(block);
        assertTrue(first.isEmpty());
        assertSame(first, TraderBlocks.of(block));
    }

    /** A fresh copy of {@link DrawingBlock} whose class loader cannot load {@link ClientOnly}. */
    private static Class<?> withoutClientOnly(boolean refuseLikeNeoForge) {
        try {
            return new HidingLoader(refuseLikeNeoForge).loadClass(DrawingBlock.class.getName());
        } catch (ClassNotFoundException e) {
            throw new AssertionError(e);
        }
    }

    private static final class HidingLoader extends ClassLoader {
        private final boolean refuseLikeNeoForge;

        HidingLoader(boolean refuseLikeNeoForge) {
            super(TraderBlocksTest.class.getClassLoader());
            this.refuseLikeNeoForge = refuseLikeNeoForge;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                if (name.equals(ClientOnly.class.getName())) {
                    if (refuseLikeNeoForge) {
                        throw new RuntimeException("Attempted to load class " + name + " for invalid dist");
                    }
                    throw new ClassNotFoundException(name);
                }
                if (!name.equals(DrawingBlock.class.getName())) {
                    return super.loadClass(name, resolve);
                }
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    byte[] bytes = bytesOf(name);
                    loaded = defineClass(name, bytes, 0, bytes.length);
                }
                return loaded;
            }
        }

        private static byte[] bytesOf(String name) {
            String path = name.replace('.', '/') + ".class";
            try (InputStream in = TraderBlocksTest.class.getClassLoader().getResourceAsStream(path)) {
                if (in == null) {
                    throw new IllegalStateException("No class file for " + name);
                }
                return in.readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
