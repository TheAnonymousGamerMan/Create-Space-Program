package com.spacemod.seam;

import com.spacemod.SpaceMod;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Copies a packet with a few fields replaced. Many vanilla packets are sent to several players as
 * one shared object, so they must never be modified in place.
 */
public final class PacketCopy {
    private PacketCopy() {}

    private static final sun.misc.Unsafe UNSAFE;

    static {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            UNSAFE = (sun.misc.Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private record ClassInfo(Field[] fields, Map<String, Field> byName) {}

    private static final Map<Class<?>, ClassInfo> CACHE = new ConcurrentHashMap<>();

    private static ClassInfo info(Class<?> cls) {
        return CACHE.computeIfAbsent(cls, c -> {
            List<Field> all = new ArrayList<>();
            Map<String, Field> byName = new HashMap<>();
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                for (Field f : k.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    all.add(f);
                    byName.putIfAbsent(f.getName(), f);
                }
            }
            return new ClassInfo(all.toArray(new Field[0]), byName);
        });
    }

    /** Reads a (possibly private) field. */
    public static Object get(Object obj, String name) {
        try {
            return field(obj.getClass(), name).get(obj);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Sets a (possibly final) field in place. Only for objects nobody else holds (inbound packets). */
    public static void set(Object obj, String name, Object value) {
        try {
            field(obj.getClass(), name).set(obj, value);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Shallow copy of {@code obj} with the given name/value pairs replaced. */
    @SuppressWarnings("unchecked")
    public static <T> T copyWith(T obj, Object... nameValues) {
        try {
            Class<?> cls = obj.getClass();
            ClassInfo info = info(cls);
            T copy = (T) UNSAFE.allocateInstance(cls);
            for (Field f : info.fields()) {
                f.set(copy, f.get(obj));
            }
            for (int i = 0; i < nameValues.length; i += 2) {
                field(cls, (String) nameValues[i]).set(copy, nameValues[i + 1]);
            }
            return copy;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not copy " + obj.getClass().getName(), e);
        }
    }

    private static Field field(Class<?> cls, String name) {
        Field f = info(cls).byName().get(name);
        if (f == null) {
            throw new IllegalStateException("No field '" + name + "' in " + cls.getName());
        }
        return f;
    }

    private static final java.util.Set<String> WARNED = ConcurrentHashMap.newKeySet();

    public static void warnOnce(String key, Throwable t) {
        if (WARNED.add(key)) {
            SpaceMod.LOGGER.error("[spacemod seam] could not rewrite {} - sending it unchanged", key, t);
        }
    }
}
