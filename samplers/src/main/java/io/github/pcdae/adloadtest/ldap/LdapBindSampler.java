package io.github.pcdae.adloadtest.ldap;

import org.apache.jmeter.config.Arguments;
import org.apache.jmeter.protocol.java.sampler.AbstractJavaSamplerClient;
import org.apache.jmeter.protocol.java.sampler.JavaSamplerContext;
import org.apache.jmeter.samplers.SampleResult;

import com.unboundid.ldap.sdk.LDAPConnection;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.ResultCode;
import com.unboundid.ldap.sdk.SimpleBindRequest;

import io.github.pcdae.adloadtest.common.Results;
import io.github.pcdae.adloadtest.common.UserProfile;

/**
 * Authentication: opens a fresh connection and performs a simple bind as the test user.
 * The sample time covers TCP connect, TLS handshake (when enabled) and the bind itself,
 * which is what an application doing "LDAP authentication" pays per login.
 *
 * <p>In {@code jmeter/ad-auth.jmx} it is the "LDAP bind" sampler, the first protocol step in the LDAP
 * thread group after the pacing step. Connection settings come from {@link LdapSupport}.
 */
public class LdapBindSampler extends AbstractJavaSamplerClient {

    private LdapSupport ldap;

    @Override
    public Arguments getDefaultParameters() {
        Arguments args = new Arguments();
        args.addArgument("username", "${username}");
        args.addArgument("password", "${password}");
        args.addArgument("profile", "${profile}");
        args.addArgument("expect", "${expect}");
        LdapSupport.addDefaults(args);
        return args;
    }

    /** Resolves this thread's DC and TLS settings once; a bad setting fails the thread at start. */
    @Override
    public void setupTest(JavaSamplerContext ctx) {
        try {
            ldap = new LdapSupport(ctx);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to initialise LDAP settings", e);
        }
    }

    /**
     * One sample: connect, bind, close. A new connection every time, so each sample pays for the TCP and
     * TLS set-up and AD sees a new logon rather than a re-bind on a pooled connection.
     */
    @Override
    public SampleResult runTest(JavaSamplerContext ctx) {
        String bindName = ldap.bindName(ctx.getParameter("username"));
        UserProfile profile = UserProfile.from(ctx);
        SampleResult result = profile.start();
        try (LDAPConnection conn = ldap.connect()) {
            conn.bind(new SimpleBindRequest(bindName, profile.password(ctx)));
            return profile.accepted(result, "SUCCESS", "bound as " + bindName + " on " + ldap.host);
        } catch (LDAPException e) {
            String code = LdapSupport.code(e);
            String message = LdapSupport.message(e);
            // AD answers a wrong password, disabled or expired account all with invalidCredentials (49),
            // so only that code is a directory rejection; anything else (timeout, connect error) is a
            // failure whatever the profile.
            return e.getResultCode() == ResultCode.INVALID_CREDENTIALS
                    ? profile.rejected(result, code, message)
                    : Results.fail(result, code, message);
        } catch (RuntimeException e) {
            return Results.fail(result, Results.codeFor(e), e.getMessage());
        }
    }
}
