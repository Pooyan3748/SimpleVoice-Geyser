package io.github.theodoremeyer.simplevoicegeyser.core.api.data;

import java.util.List;

/**
 * Represents a config key with a path and default value
 * @param config the config this key belongs to
 * @param path path of key
 * @param def key default
 * @param <T> the type of key (like Boolean or String)
 */
public record ConfigKey<T>(SvgConfig config, String path, T def) {

    /**
     * Get the value of this key from the config file, or the default if not set
     * @return the key value
     */
    @SuppressWarnings("unchecked")
    public T get() {
        SvgFile file = config.getFile();

        Object value;
        if (def instanceof String s) value = file.getString(path, s);
        else if (def instanceof Integer i) value = file.getInt(path, i);
        else if (def instanceof Boolean b) value = file.getBoolean(path, b);
        else if (def instanceof Double d) value = file.getDouble(path, d);
        else if (def instanceof List<?> list) {
            value = file.getStringList(path, list.stream().map(String::valueOf).toList());
        } else throw new IllegalStateException("Unsupported default for " + path);

        if (value == null) return def;
        return (T) value;
    }

    /**
     * Set The value of this key in the config file
     * @param value value to set to
     * @throws IllegalArgumentException if value is not the same type as default
     * Don't use very often
     */
    public void set(T value) {
        SvgFile file = config.getFile();
        file.set(path, value);
        file.save();
    }

    /**
     * Checks whether the key exists in the config file
     * @return true if the key exists, false otherwise
     */
    public boolean exists() {
        return config.getFile().has(path);
    }
}
