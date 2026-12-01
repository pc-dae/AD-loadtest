package io.github.pcdae.adloadtest.common;

import java.nio.charset.StandardCharsets;

import org.apache.jmeter.samplers.SampleResult;

/**
 * Helpers for filling in a {@link SampleResult} consistently across samplers.
 *
 * <p>Every sample carries a short response code (for example {@code SUCCESS}, {@code TGT_ISSUED},
 * {@code INVALID_CREDENTIALS} or {@code NT_STATUS_C000006D}). The response code ends up in the JTL file,
 * the HTML report and the {@code code} label of {@code adlt_errors_total}, so it must stay low-cardinality:
 * no user names or timestamps. The human-readable detail goes in the response message instead.
 *
 * <p>Samplers normally go through {@link UserProfile#accepted} and {@link UserProfile#rejected}, which
 * call {@link #ok} or {@link #fail} depending on the expected outcome. They call {@link #fail} directly
 * for errors that are never an expected outcome (timeouts, connection failures and so on).
 */
public final class Results {

    private Results() {
    }

    /** A new text result with the timer started. */
    public static SampleResult start() {
        SampleResult result = new SampleResult();
        result.setDataType(SampleResult.TEXT);
        result.sampleStart();
        return result;
    }

    /**
     * Marks the sample successful. Stops the timer unless the sampler already did, which lets a sampler
     * exclude clean-up work from the measured time by calling {@code sampleEnd()} itself first.
     */
    public static SampleResult ok(SampleResult result, String code, String message) {
        if (result.getEndTime() == 0) {
            result.sampleEnd();
        }
        result.setSuccessful(true);
        result.setResponseCode(code);
        result.setResponseMessage(message);
        result.setResponseData(message, StandardCharsets.UTF_8.name());
        return result;
    }

    /** Marks the sample failed, stopping the timer as {@link #ok} does. */
    public static SampleResult fail(SampleResult result, String code, String message) {
        if (result.getEndTime() == 0) {
            result.sampleEnd();
        }
        result.setSuccessful(false);
        result.setResponseCode(code);
        result.setResponseMessage(message == null ? code : message);
        result.setResponseData(result.getResponseMessage(), StandardCharsets.UTF_8.name());
        return result;
    }

    /**
     * A short, low-cardinality error code derived from the exception type. The root cause is used, since
     * it is usually the informative one, e.g. {@code SocketTimeoutException} rather than a wrapper.
     */
    public static String codeFor(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName();
    }
}
