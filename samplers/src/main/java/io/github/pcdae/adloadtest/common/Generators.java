package io.github.pcdae.adloadtest.common;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.apache.jmeter.protocol.java.sampler.JavaSamplerContext;
import org.apache.jmeter.threads.JMeterContextService;
import org.apache.jmeter.util.JMeterUtils;

/**
 * Splits a run across load generators and domain controllers.
 *
 * <p>In distributed mode every generator (JMeter server) runs the whole plan, so run-wide totals and
 * rates are divided between them: {@code generator.count} is sent with the run, {@code generator.index}
 * (0-based) is set when each server starts. A single JMeter process is generator 0 of 1.
 *
 * <p>{@code ad.host} may list several domain controllers, comma separated. Each thread sticks to one,
 * like a Windows client does once the DC locator has picked one, and threads are spread over the list
 * starting at a different DC on each generator.
 *
 * <p>Used by {@link PacingSampler} (to divide rates and attempt totals), by the LDAP and NTLM samplers
 * (to pick the thread's DC) and by the Kerberos support code (to order the KDCs in the generated
 * krb5.conf). Everything here is stateless and reads JMeter properties, so it is safe to call from any
 * thread.
 */
public final class Generators {

    private Generators() {
    }

    /**
     * This load generator's 0-based position, from the {@code generator.index} property. The Compose file
     * and the chart's StatefulSet set it when each JMeter server starts; a stand-alone JMeter is 0.
     */
    public static int index() {
        return Math.max(0, JMeterUtils.getPropDefault("generator.index", 0));
    }

    /** How many load generators share the run, from {@code generator.count} (sent by the controller). */
    public static int count() {
        return Math.max(1, JMeterUtils.getPropDefault("generator.count", 1));
    }

    /** This generator's part of a run-wide total, so the parts add up to exactly {@code total}. */
    public static long share(long total) {
        int n = count();
        // Clamp in case a server was started with an index beyond the count used for this run.
        int i = Math.min(index(), n - 1);
        // Integer division, with the remainder handed out one each to the lowest-numbered generators,
        // e.g. 10 attempts over 3 generators gives 4, 3 and 3.
        return total / n + (i < total % n ? 1 : 0);
    }

    /** This generator's part of a run-wide rate. */
    public static double share(double rate) {
        return rate / count();
    }

    /** The domain controllers in {@code ad.host} (comma separated), blanks removed. */
    public static List<String> hosts(JavaSamplerContext ctx, String defaultHost) {
        return Arrays.stream(Params.get(ctx, "ad.host", defaultHost).split(","))
                .map(String::trim)
                .filter(h -> !h.isEmpty())
                .toList();
    }

    /** The domain controller for the current thread. */
    public static String hostForThread(JavaSamplerContext ctx, String defaultHost) {
        List<String> hosts = hosts(ctx, defaultHost);
        // Thread numbers are per thread group, so each group spreads its threads round-robin over the
        // DCs. Adding the generator index offsets the starting DC on each generator.
        int thread = JMeterContextService.getContext().getThreadNum();
        return hosts.get(Math.floorMod(thread + index(), hosts.size()));
    }

    /** The host list starting at this generator's first DC, e.g. for the order of KDCs in krb5.conf. */
    public static List<String> rotated(List<String> hosts) {
        List<String> out = new ArrayList<>(hosts);
        if (!out.isEmpty()) {
            Collections.rotate(out, -(index() % out.size()));
        }
        return out;
    }
}
