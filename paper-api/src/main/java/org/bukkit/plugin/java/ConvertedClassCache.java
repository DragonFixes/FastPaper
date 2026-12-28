package org.bukkit.plugin.java;

import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Holds classes of one plugin jar in the form {@link org.bukkit.UnsafeValues#processClass} returns them.
 * Used by several threads at once.
 */
@ApiStatus.Internal
@NullMarked
public interface ConvertedClassCache {

    /**
     * @param path path of the class in the jar, such as {@code com/example/Main.class}
     * @return the converted class, owned by the caller, or {@code null} if it has to be read from the jar
     */
    byte @Nullable [] get(String path);

    /**
     * Offers a class that was read from the jar and converted.
     *
     * @param path path of the class in the jar
     * @param converted the converted class, which must not be modified afterwards
     */
    void put(String path, byte[] converted);
}
