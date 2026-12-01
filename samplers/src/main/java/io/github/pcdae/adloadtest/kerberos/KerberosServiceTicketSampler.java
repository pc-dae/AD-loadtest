package io.github.pcdae.adloadtest.kerberos;

import java.util.concurrent.CompletionException;

import javax.security.auth.Subject;
import javax.security.auth.kerberos.KerberosTicket;
import javax.security.auth.login.LoginContext;

import org.apache.jmeter.config.Arguments;
import org.apache.jmeter.protocol.java.sampler.AbstractJavaSamplerClient;
import org.apache.jmeter.protocol.java.sampler.JavaSamplerContext;
import org.apache.jmeter.samplers.SampleResult;
import org.ietf.jgss.GSSContext;
import org.ietf.jgss.GSSException;
import org.ietf.jgss.GSSManager;
import org.ietf.jgss.GSSName;
import org.ietf.jgss.Oid;

import io.github.pcdae.adloadtest.common.Params;
import io.github.pcdae.adloadtest.common.Results;
import io.github.pcdae.adloadtest.common.UserProfile;

/**
 * Authorisation to a service: uses the thread's TGT to request a service ticket (TGS-REQ/TGS-REP)
 * for {@code kerberos.spn}, then builds the AP-REQ a client would send to that service. In AD the
 * TGS step is where the user's group memberships (the PAC) are assembled.
 *
 * <p>Java caches service tickets in the Subject, so cached ones are dropped first to make sure
 * every sample really goes to the KDC.
 *
 * <p>In {@code jmeter/ad-auth.jmx} it is the "Kerberos service ticket (TGS)" sampler in the Kerberos
 * thread group and the "Computer Kerberos service ticket (TGS)" sampler in the Computers thread group.
 * It must follow a {@link KerberosTgtSampler} in the same iteration, which leaves the TGT in a thread
 * variable (see {@link KerberosSupport}). The AP-REQ is built but never sent: the load on the DC is the
 * TGS exchange.
 */
public class KerberosServiceTicketSampler extends AbstractJavaSamplerClient {

    /** The Kerberos v5 GSS-API mechanism OID. */
    private static final Oid KRB5_MECH;

    static {
        try {
            KRB5_MECH = new Oid("1.2.840.113554.1.2.2");
        } catch (GSSException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private String spn;

    @Override
    public Arguments getDefaultParameters() {
        Arguments args = new Arguments();
        args.addArgument("profile", "${profile}");
        args.addArgument("expect", "${expect}");
        Params.addPropertyBacked(args, "kerberos.spn", "ldap@dc1.lab.local");
        return args;
    }

    @Override
    public void setupTest(JavaSamplerContext ctx) {
        spn = Params.get(ctx, "kerberos.spn", "ldap@dc1.lab.local");
    }

    /**
     * One sample: drop cached service tickets, then run GSS-API context initiation as the thread's
     * Subject, which makes the JDK send the TGS-REQ and build the AP-REQ.
     */
    @Override
    public SampleResult runTest(JavaSamplerContext ctx) {
        UserProfile profile = UserProfile.from(ctx);
        SampleResult result = profile.start();
        LoginContext lc = KerberosSupport.current();
        if (lc == null) {
            // Expected when the KDC rightly refused this iteration's (disabled or expired) user a TGT.
            // The same holds on a bad-password iteration; for anyone else NO_TGT counts as a failure.
            return profile.rejected(result, "NO_TGT", "No TGT on this thread; the Kerberos TGT sampler did not get one");
        }
        Subject subject = lc.getSubject();
        // Keep only the TGT (krbtgt/REALM); remove service tickets from earlier samples so the JDK can't
        // satisfy this request from its cache.
        subject.getPrivateCredentials(KerberosTicket.class)
                .removeIf(t -> !t.getServer().getName().startsWith("krbtgt/"));
        try {
            // Run as the logged-in Subject so the GSS-API uses its TGT rather than looking for default
            // credentials. Subject.callAs wraps any exception from the action in a CompletionException.
            int tokenLength = Subject.callAs(subject, this::initContext);
            return profile.accepted(result, "TICKET_ISSUED", "service ticket for " + spn + " (AP-REQ " + tokenLength + " bytes)");
        } catch (CompletionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            // GSS errors become e.g. GSS_NO_VALID_CREDENTIALS_PROVIDED (from the major status string).
            // A KDC refusal here is a failure for every profile: the user already holds a valid TGT.
            String code = cause instanceof GSSException g ? "GSS_" + g.getMajorString().toUpperCase().replace(' ', '_')
                    : Results.codeFor(cause);
            return Results.fail(result, code, cause.getMessage());
        } catch (RuntimeException e) {
            return Results.fail(result, Results.codeFor(e), e.getMessage());
        }
    }

    /**
     * Creates a Kerberos GSS context for {@code spn} and produces the first token. Getting that token
     * requires a service ticket, so this is where the TGS-REQ/TGS-REP round trip happens. Mutual
     * authentication and delegation are off, so a single call completes the client side.
     *
     * @return the AP-REQ token length in bytes (reported in the sample message; large for "heavy" users)
     */
    private int initContext() throws GSSException {
        GSSManager manager = GSSManager.getInstance();
        // "service@host" form, e.g. ldap@dc1.lab.local, mapped by the JDK to the SPN ldap/dc1.lab.local.
        GSSName server = manager.createName(spn, GSSName.NT_HOSTBASED_SERVICE);
        GSSContext context = manager.createContext(server, KRB5_MECH, null, GSSContext.DEFAULT_LIFETIME);
        try {
            context.requestMutualAuth(false);
            context.requestCredDeleg(false);
            byte[] token = context.initSecContext(new byte[0], 0, 0);
            return token == null ? 0 : token.length;
        } finally {
            context.dispose();
        }
    }
}
