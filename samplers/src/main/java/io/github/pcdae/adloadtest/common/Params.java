package io.github.pcdae.adloadtest.common;

import org.apache.jmeter.config.Arguments;
import org.apache.jmeter.protocol.java.sampler.JavaSamplerContext;
import org.apache.jmeter.util.JMeterUtils;

/**
 * Sampler parameters fall back to a JMeter property of the same name, so shared settings
 * (host, realm, ports...) live in one properties file and the test plan only has to pass
 * per-sample values such as the username.
 *
 * <p>Lookup order for {@code name}: the Java Request's parameter (if present and not blank), then the
 * JMeter property {@code name} (from {@code jmeter/lab.properties}, {@code -J} options or the
 * controller), then {@code defaultValue}. Used by every sampler in this module.
 */
public final class Params {

    private Params() {
    }

    /** The trimmed parameter or property value, or {@code defaultValue} when neither is set. */
    public static String get(JavaSamplerContext ctx, String name, String defaultValue) {
        String value = ctx.getParameter(name);
        if (value == null || value.isBlank()) {
            value = JMeterUtils.getPropDefault(name, defaultValue);
        }
        return value == null ? null : value.trim();
    }

    /** As {@link #get}, parsed as an int; a malformed value throws {@link NumberFormatException}. */
    public static int getInt(JavaSamplerContext ctx, String name, int defaultValue) {
        return Integer.parseInt(get(ctx, name, Integer.toString(defaultValue)));
    }

    /** As {@link #get}, parsed as a double; a malformed value throws {@link NumberFormatException}. */
    public static double getDouble(JavaSamplerContext ctx, String name, double defaultValue) {
        return Double.parseDouble(get(ctx, name, Double.toString(defaultValue)));
    }

    /** As {@link #get}, parsed as a boolean: only "true" (any case) is true. */
    public static boolean getBool(JavaSamplerContext ctx, String name, boolean defaultValue) {
        return Boolean.parseBoolean(get(ctx, name, Boolean.toString(defaultValue)));
    }

    /**
     * Adds a parameter whose GUI default reads the matching JMeter property. This only affects what the
     * JMeter GUI pre-fills when the sampler is added to a plan; at run time {@link #get} does the
     * fallback anyway.
     */
    public static void addPropertyBacked(Arguments args, String name, String defaultValue) {
        args.addArgument(name, "${__P(" + name + "," + defaultValue + ")}");
    }
}
