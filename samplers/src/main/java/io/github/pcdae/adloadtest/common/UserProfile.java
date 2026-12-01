package io.github.pcdae.adloadtest.common;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.jmeter.protocol.java.sampler.JavaSamplerContext;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.samplers.Sampler;
import org.apache.jmeter.threads.JMeterContextService;
import org.apache.jmeter.threads.JMeterVariables;
import org.apache.jmeter.util.JMeterUtils;

/**
 * The test user's profile and expected outcome, from the users CSV's {@code profile} and {@code expect}
 * columns. Disabled and expired accounts are expected to be rejected, so a rejection is a pass for them
 * and a successful login a failure.
 *
 * <p>Failure testing: with {@code badPassword.percent} set, that share of iterations (login attempts)
 * send a wrong password and are expected to be rejected, under the profile "bad-password". Every sampler
 * in the iteration sees the same decision. On a domain with an account lockout policy, set
 * {@code badPassword.maxPerUser} below the lockout threshold: once a user has had that many bad attempts
 * in this load generator's run, their later attempts use the right password.
 *
 * <p>Samples for profiles worth comparing (heavy, deep, disabled, expired, computer, bad-password) are
 * labelled "&lt;sampler&gt; [&lt;profile&gt;]" so the dashboard shows them separately; set the JMeter
 * property {@code label.byProfile=false} to keep one label per sampler.
 *
 * <p>Every user-facing sampler (LDAP bind, LDAP authz, Kerberos TGT and service ticket, NTLM) creates one
 * of these at the start of each sample with {@link #from}, starts its result with {@link #start}, and
 * reports the directory's answer through {@link #accepted} or {@link #rejected}. Errors that are not an
 * answer from the directory (timeouts, connection failures) bypass it and go straight to
 * {@link Results#fail}, so they always count as failures whatever the profile.
 */
public final class UserProfile {

    public static final String BAD_PASSWORD = "bad-password";

    /** Profiles that get their own sample label; "standard" and "nested" stay under the plain label. */
    private static final Set<String> LABELLED = Set.of("heavy", "deep", "disabled", "expired", "computer", BAD_PASSWORD);
    private static final String ITERATION_VAR = "adloadtest.profile.iteration";
    private static final String BAD_VAR = "adloadtest.profile.badPassword";
    private static final String WRONG_SUFFIX = "-wrong";

    /** Bad attempts per user in the current run, keyed by test start so a JMeter server's next run starts afresh. */
    private static final Map<String, AtomicInteger> BAD_ATTEMPTS = new ConcurrentHashMap<>();
    /** Test start time of the run {@link #BAD_ATTEMPTS} belongs to. */
    private static volatile long badAttemptsRun;

    private final String profile;
    private final boolean expectRejection;
    private final boolean badPassword;

    private UserProfile(String profile, boolean expectRejection, boolean badPassword) {
        this.profile = profile;
        this.expectRejection = expectRejection;
        this.badPassword = badPassword;
    }

    /**
     * The profile for the current sample. A bad-password iteration overrides the CSV profile: whatever the
     * account, a wrong password must be rejected.
     */
    public static UserProfile from(JavaSamplerContext ctx) {
        String profile = column(ctx, "profile", "standard");
        boolean expectRejection = "fail".equalsIgnoreCase(column(ctx, "expect", "ok"));
        if (badPasswordThisIteration(ctx.getParameter("username"))) {
            return new UserProfile(BAD_PASSWORD, true, true);
        }
        return new UserProfile(profile, expectRejection, false);
    }

    /** CSV columns missing from an older users file are left as unresolved ${...} references. */
    private static String column(JavaSamplerContext ctx, String name, String defaultValue) {
        String value = ctx.getParameter(name, defaultValue);
        return value == null || value.isBlank() || value.startsWith("${") ? defaultValue : value.trim();
    }

    /** Decided once per iteration and kept in thread variables, so the iteration's samplers agree. */
    private static boolean badPasswordThisIteration(String username) {
        JMeterVariables vars = JMeterContextService.getContext().getVariables();
        if (vars == null) {
            return false;
        }
        // The first sampler of an iteration makes the decision and tags it with the iteration number;
        // later samplers in the same iteration (e.g. the Kerberos service ticket after the TGT) reuse it.
        Integer iteration = vars.getIteration();
        if (iteration.equals(vars.getObject(ITERATION_VAR))) {
            return Boolean.TRUE.equals(vars.getObject(BAD_VAR));
        }
        boolean bad = chooseBadPassword(username);
        vars.putObject(ITERATION_VAR, iteration);
        vars.putObject(BAD_VAR, bad);
        return bad;
    }

    /**
     * Picks this attempt as a bad-password one with probability {@code badPassword.percent} / 100, unless
     * the user has already had {@code badPassword.maxPerUser} bad attempts in this run.
     */
    private static boolean chooseBadPassword(String username) {
        double percent = Double.parseDouble(JMeterUtils.getPropDefault("badPassword.percent", "0"));
        if (percent <= 0 || ThreadLocalRandom.current().nextDouble(100) >= percent) {
            return false;
        }
        int maxPerUser = JMeterUtils.getPropDefault("badPassword.maxPerUser", 0);
        if (maxPerUser <= 0 || username == null || username.startsWith("${")) {
            return true;
        }
        // Reset the per-user counts at the start of each run. Double-checked so only one thread clears
        // the map; the volatile field makes the new run id visible to the other threads.
        long run = JMeterContextService.getTestStartTime();
        if (badAttemptsRun != run) {
            synchronized (BAD_ATTEMPTS) {
                if (badAttemptsRun != run) {
                    BAD_ATTEMPTS.clear();
                    badAttemptsRun = run;
                }
            }
        }
        // Atomic per-user count, shared by all threads (and thread groups) on this load generator.
        return BAD_ATTEMPTS.computeIfAbsent(username.toLowerCase(), u -> new AtomicInteger()).incrementAndGet() <= maxPerUser;
    }

    /** True when the directory should refuse this login (disabled or expired account, or bad password). */
    public boolean expectRejection() {
        return expectRejection;
    }

    /** The password to send: the CSV one, or a wrong one on a bad-password attempt. */
    public String password(JavaSamplerContext ctx) {
        String password = ctx.getParameter("password");
        return badPassword ? password + WRONG_SUFFIX : password;
    }

    /**
     * Starts the sample's timer and, for the profiles worth comparing (see the class comment), renames the sample to
     * "&lt;sampler name&gt; [&lt;profile&gt;]" so it shows as its own transaction in the report and on
     * the dashboard.
     */
    public SampleResult start() {
        SampleResult result = Results.start();
        Sampler sampler = JMeterContextService.getContext().getCurrentSampler();
        if (sampler != null && LABELLED.contains(profile) && JMeterUtils.getPropDefault("label.byProfile", true)) {
            result.setSampleLabel(sampler.getName() + " [" + profile + "]");
        }
        return result;
    }

    /** The directory accepted the credentials. */
    public SampleResult accepted(SampleResult result, String code, String message) {
        if (expectRejection) {
            return Results.fail(result, "UNEXPECTED_SUCCESS", profile + " account was accepted: " + message);
        }
        return Results.ok(result, code, message);
    }

    /** The directory rejected the credentials (as opposed to a timeout or other error). */
    public SampleResult rejected(SampleResult result, String code, String message) {
        if (expectRejection) {
            // Keep the directory's code (e.g. KDC_ERR_CLIENT_REVOKED) so passes can still be told apart.
            return Results.ok(result, code, profile + " rejected as expected: " + message);
        }
        return Results.fail(result, code, message);
    }
}
