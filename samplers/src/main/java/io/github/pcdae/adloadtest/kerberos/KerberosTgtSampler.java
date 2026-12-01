package io.github.pcdae.adloadtest.kerberos;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.security.auth.login.LoginContext;
import javax.security.auth.login.LoginException;

import org.apache.jmeter.config.Arguments;
import org.apache.jmeter.protocol.java.sampler.AbstractJavaSamplerClient;
import org.apache.jmeter.protocol.java.sampler.JavaSamplerContext;
import org.apache.jmeter.samplers.SampleResult;

import io.github.pcdae.adloadtest.common.Params;
import io.github.pcdae.adloadtest.common.Results;
import io.github.pcdae.adloadtest.common.UserProfile;

/**
 * Authentication: obtains a TGT for the test user from the KDC (AS-REQ/AS-REP, including the
 * pre-authentication round trip). The resulting credentials are kept for this thread so a
 * following {@link KerberosServiceTicketSampler} can request service tickets with them.
 *
 * <p>In {@code jmeter/ad-auth.jmx} it is the "Kerberos TGT (AS)" sampler in the Kerberos thread group
 * (users from {@code users.csv}) and the "Computer Kerberos TGT (AS)" sampler in the Computers thread
 * group (machine accounts such as {@code LTPC00001$} from {@code computers.csv}). The sampler is the same;
 * only the account differs.
 *
 * <p>A LoginException carrying a KDC error code is the directory refusing the login, which may be the
 * expected outcome (see {@link UserProfile}); anything else, such as no reachable KDC or a timeout, is
 * always a failure.
 */
public class KerberosTgtSampler extends AbstractJavaSamplerClient {

    private String realm;

    @Override
    public Arguments getDefaultParameters() {
        Arguments args = new Arguments();
        args.addArgument("username", "${username}");
        args.addArgument("password", "${password}");
        args.addArgument("profile", "${profile}");
        args.addArgument("expect", "${expect}");
        Params.addPropertyBacked(args, "ad.realm", "LAB.LOCAL");
        Params.addPropertyBacked(args, "ad.host", "dc1.lab.local");
        return args;
    }

    /** Reads the realm and makes sure the JVM's krb5.conf points at the DCs in {@code ad.host}. */
    @Override
    public void setupTest(JavaSamplerContext ctx) {
        realm = Params.get(ctx, "ad.realm", "LAB.LOCAL");
        KerberosSupport.configure(ctx, realm);
    }

    /** One sample: a fresh JAAS login for the user, which performs the AS exchange with the KDC. */
    @Override
    public SampleResult runTest(JavaSamplerContext ctx) {
        String username = ctx.getParameter("username");
        // Bare names (ltuser00001, LTPC00001$) get the realm appended.
        String principal = username.contains("@") ? username : username + "@" + realm;
        UserProfile profile = UserProfile.from(ctx);
        char[] password = profile.password(ctx).toCharArray();

        SampleResult result = profile.start();
        try {
            LoginContext lc = KerberosSupport.login(principal, password);
            // Stop the clock before logging out the previous iteration's context, which isn't AD work.
            result.sampleEnd();
            KerberosSupport.replaceCurrent(lc);
            return profile.accepted(result, "TGT_ISSUED", "TGT issued for " + principal);
        } catch (LoginException e) {
            // Clear the thread's TGT so the service ticket sampler reports NO_TGT instead of reusing an
            // older one.
            KerberosSupport.replaceCurrent(null);
            String code = kdcErrorCode(e);
            // A KDC error is the directory saying no; anything else (no KDC, timeout) is a test failure.
            return code.startsWith("KDC_ERR") || code.startsWith("KRB_")
                    ? profile.rejected(result, code, e.getMessage())
                    : Results.fail(result, code, e.getMessage());
        } catch (RuntimeException e) {
            KerberosSupport.replaceCurrent(null);
            return Results.fail(result, Results.codeFor(e), e.getMessage());
        }
    }

    /**
     * The JDK reports KDC errors as a message ending in "(code)"; turn the common ones into
     * stable names so the dashboard groups them sensibly.
     *
     * @return a name from the table below, {@code KDC_ERR_<n>} for other KDC codes, or the root exception's
     *         class name when the message carries no code
     */
    static String kdcErrorCode(LoginException e) {
        Matcher m = KDC_CODE.matcher(String.valueOf(e.getMessage()));
        if (!m.find()) {
            return Results.codeFor(e);
        }
        int code = Integer.parseInt(m.group(1));
        return KDC_ERRORS.getOrDefault(code, "KDC_ERR_" + code);
    }

    /** A number in brackets at the end of the message, e.g. "Pre-authentication information was invalid (24)". */
    private static final Pattern KDC_CODE = Pattern.compile("\\((\\d+)\\)\\s*$");

    /**
     * RFC 4120 error codes seen in AD logons. On AD, CLIENT_REVOKED is a disabled, expired or locked-out
     * account, KEY_EXPIRED an expired password and PREAUTH_FAILED a wrong password.
     */
    private static final Map<Integer, String> KDC_ERRORS = Map.of(
            6, "KDC_ERR_C_PRINCIPAL_UNKNOWN",
            12, "KDC_ERR_POLICY",
            14, "KDC_ERR_ETYPE_NOSUPP",
            18, "KDC_ERR_CLIENT_REVOKED",
            23, "KDC_ERR_KEY_EXPIRED",
            24, "KDC_ERR_PREAUTH_FAILED",
            37, "KRB_AP_ERR_SKEW",
            68, "KDC_ERR_WRONG_REALM");

    /** Logs out the thread's last TGT when the thread finishes. */
    @Override
    public void teardownTest(JavaSamplerContext ctx) {
        KerberosSupport.replaceCurrent(null);
    }
}
