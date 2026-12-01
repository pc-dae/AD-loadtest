package io.github.pcdae.adloadtest.common;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.apache.jmeter.config.Arguments;
import org.apache.jmeter.protocol.java.sampler.AbstractJavaSamplerClient;
import org.apache.jmeter.protocol.java.sampler.JavaSamplerContext;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.threads.JMeterContext.TestLogicalAction;
import org.apache.jmeter.threads.JMeterContextService;

import io.github.pcdae.adloadtest.metrics.WorkerMetrics;

/**
 * First step of every iteration (one login attempt) in a protocol's thread group. It records nothing,
 * it only shapes the load:
 *
 * <ul>
 * <li>{@code <protocol>.rate}: attempts per second for the whole run, shared by all the group's
 * threads. Attempts are spaced evenly; when the threads can't keep up the run simply falls behind
 * rather than bursting to catch up, so the rate is a ceiling.</li>
 * <li>{@code <protocol>.iterations}: total attempts for the run. Once they have all started, the
 * group's threads stop, so the run ends on the count (or on {@code duration}, whichever is first).</li>
 * </ul>
 *
 * Both are run-wide figures, divided between load generators (see {@link Generators}); 0 means no limit.
 *
 * <p>In {@code jmeter/ad-auth.jmx} it is the "Pacing" Java Request at the top of each of the LDAP,
 * Kerberos, Computers and NTLM thread groups, with the {@code protocol} parameter set to {@code ldap},
 * {@code kerberos}, {@code computer} or {@code ntlm}. It also starts {@link WorkerMetrics}, as it is the
 * first sampler to run on every load generator.
 *
 * <p>JMeter creates one instance per thread, but all of a group's threads must share one budget, so the
 * state lives in a static {@link Gate} per protocol and run, updated with lock-free atomics.
 */
public class PacingSampler extends AbstractJavaSamplerClient {

    /** Per protocol and test run: JMeter servers keep their JVM between runs. */
    private static final Map<String, Gate> GATES = new ConcurrentHashMap<>();

    private Gate gate;

    @Override
    public Arguments getDefaultParameters() {
        Arguments args = new Arguments();
        args.addArgument("protocol", "ldap");
        return args;
    }

    /**
     * Runs once per thread at thread start. Finds (or creates) the shared gate for this protocol and run,
     * dropping gates left over from earlier runs in the same JVM.
     */
    @Override
    public void setupTest(JavaSamplerContext ctx) {
        WorkerMetrics.ensureStarted();
        String protocol = ctx.getParameter("protocol", "ldap");
        // The test start time identifies the run, so a JMeter server's next run gets fresh counters.
        long testStart = JMeterContextService.getTestStartTime();
        GATES.keySet().removeIf(k -> !k.endsWith("@" + testStart));
        gate = GATES.computeIfAbsent(protocol + "@" + testStart, k -> new Gate(
                Generators.share(Params.getDouble(ctx, protocol + ".rate", 0)),
                Generators.share(Params.getInt(ctx, protocol + ".iterations", 0))));
    }

    /**
     * Admits the iteration and waits for its time slot. The result is marked as ignored, so listeners
     * (the JTL file, the HTML report and the Prometheus listener) never see it.
     */
    @Override
    public SampleResult runTest(JavaSamplerContext ctx) {
        SampleResult result = new SampleResult();
        result.setIgnore();
        if (!gate.admit()) {
            // Attempt budget used up: skip the rest of this iteration (so the protocol samplers don't
            // run) and stop the thread. Once every thread has stopped, the thread group ends.
            result.setStopThread(true);
            result.setTestLogicalAction(TestLogicalAction.START_NEXT_ITERATION_OF_THREAD);
            return result;
        }
        try {
            gate.awaitSlot();
        } catch (InterruptedException e) {
            // Interrupted while waiting (e.g. the run is being stopped): skip the attempt rather than
            // sending it late.
            Thread.currentThread().interrupt();
            result.setTestLogicalAction(TestLogicalAction.START_NEXT_ITERATION_OF_THREAD);
        }
        return result;
    }

    /** The shared attempt counter and rate limiter for one protocol in one run. Thread-safe. */
    private static final class Gate {
        private final long limit;
        private final long intervalNanos;
        private final AtomicLong started = new AtomicLong();
        /** When the next attempt may start ({@link System#nanoTime()}); MIN_VALUE until the first one. */
        private final AtomicLong nextSlot = new AtomicLong(Long.MIN_VALUE);

        Gate(double ratePerSecond, long limit) {
            this.limit = limit;
            // e.g. 33.4 attempts/s gives one slot every ~29.94 ms; 0 disables rate limiting.
            this.intervalNanos = ratePerSecond > 0 ? Math.round(1_000_000_000d / ratePerSecond) : 0;
        }

        /** Counts this attempt; false once {@code limit} attempts have started (never false when 0). */
        boolean admit() {
            return limit <= 0 || started.incrementAndGet() <= limit;
        }

        /**
         * Claims the next free slot and sleeps until it. Slots are handed out one {@code intervalNanos}
         * apart, so the threads together start at most one attempt per interval.
         */
        void awaitSlot() throws InterruptedException {
            if (intervalNanos == 0) {
                return;
            }
            long now = System.nanoTime();
            long prev;
            long slot;
            // Compare-and-set loop: claim slot = max(next free slot, now) and move the next free slot
            // one interval on. Taking max with "now" means slots missed while the threads were busy are
            // dropped, not replayed, which is why the run falls behind instead of bursting.
            do {
                prev = nextSlot.get();
                slot = prev == Long.MIN_VALUE ? now : Math.max(prev, now);
            } while (!nextSlot.compareAndSet(prev, slot + intervalNanos));
            long wait = slot - now;
            if (wait > 0) {
                Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
            }
        }
    }
}
