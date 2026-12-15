package cz.insuit.eet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.security.InvalidKeyException;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.Security;
import java.security.Signature;
import java.security.SignatureException;
import java.security.SignatureSpi;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.condition.JRE;
import org.w3c.dom.Document;

/**
 * What the issue on remote KMS signing asks: a key the JVM cannot read, signed through a JCA provider, works with
 * {@code Signer.of} as it is. The "KMS" here is the test keystore's key behind {@link Kms}.
 */
// Provider(String, String, String) is Java 9+; JDK 8 has only the double-version one, deprecated since.
@EnabledForJreRange(min = JRE.JAVA_9)
class RemoteKeyTest {

    private static @Nullable Provider kms;

    private static final class KmsProvider extends Provider {
        private static final long serialVersionUID = 1;

        KmsProvider() {
            super("test-kms", "1", "signs by a remote call");
            put("Signature.SHA256withRSA", RemoteSignature.class.getName());
        }
    }

    private static volatile boolean down;
    private static final AtomicInteger signed = new AtomicInteger();

    @BeforeAll
    static void register() {
        kms = new KmsProvider();
        Security.addProvider(kms);
    }

    @AfterAll
    static void unregister() {
        Security.removeProvider("test-kms");
    }

    /** What a KMS hands out: a key id, no key material. */
    static final class RemoteKey implements PrivateKey {
        private static final long serialVersionUID = 1;

        @Override
        public String getAlgorithm() {
            return "RSA";
        }

        @Override
        public @Nullable String getFormat() {
            return null;
        }

        @Override
        public byte @Nullable [] getEncoded() {
            return null;
        }
    }

    /** The provider's side of the wire: signs the bytes it is given, or fails as a network would. */
    public static final class RemoteSignature extends SignatureSpi {
        private @Nullable Signature remote;

        @Override
        protected void engineInitSign(PrivateKey key) throws InvalidKeyException {
            if (!(key instanceof RemoteKey)) throw new InvalidKeyException("not a remote key");
            try {
                remote = Signature.getInstance("SHA256withRSA", "SunRsaSign");
                remote.initSign(realKey());
            } catch (Exception e) {
                throw new InvalidKeyException(e);
            }
        }

        private Signature signing() throws SignatureException {
            Signature s = remote;
            if (s == null) throw new SignatureException("not initialised");
            return s;
        }

        @Override
        protected void engineInitVerify(java.security.PublicKey key) throws InvalidKeyException {
            throw new InvalidKeyException("signs only");
        }

        @Override
        protected void engineUpdate(byte b) throws SignatureException {
            signing().update(b);
        }

        @Override
        protected void engineUpdate(byte[] b, int off, int len) throws SignatureException {
            signing().update(b, off, len);
        }

        @Override
        protected byte[] engineSign() throws SignatureException {
            if (down) throw new SignatureException("the KMS did not answer");
            signed.incrementAndGet();
            return signing().sign();
        }

        @Override
        protected boolean engineVerify(byte[] sigBytes) {
            throw new UnsupportedOperationException();
        }

        @Override
        @Deprecated
        protected void engineSetParameter(String param, Object value) {}

        @Override
        @Deprecated
        protected @Nullable Object engineGetParameter(String param) {
            throw new UnsupportedOperationException(param);
        }
    }

    private static PrivateKey realKey() throws Exception {
        return TestKeys.signer().key();
    }

    private static Signer remote() throws Exception {
        return Signer.of(new RemoteKey(), TestKeys.signer().certificate());
    }

    @Test
    void aProviderThatSignsRemotelyMakesAMessageTheServiceAccepts() throws Exception {
        down = false;
        int before = signed.get();
        Document doc = SoapTest.parse(
                Soap.request(Submission.of(SoapTest.sale()), Instant.now().atOffset(ZoneOffset.UTC), remote()));
        assertEquals(TestKeys.signer().certificate(), Soap.signedBy(doc));
        assertEquals(before + 1, signed.get(), "the provider signed it");
    }

    @Test
    void theRenewalTokenIsSignedThroughTheProviderToo() throws Exception {
        down = false;
        Renewal viaKms = new Renewal(URI.create("http://127.0.0.1:1/api"), remote(), Clock.systemUTC());
        viaKms.close(); // token() holds nothing open
        int before = signed.get();
        String token = viaKms.token();
        assertEquals(before + 1, signed.get(), "the provider signed it");
        String[] parts = token.split("\\.", -1);
        Signature check = Signature.getInstance("SHA256withRSA");
        check.initVerify(TestKeys.signer().certificate());
        check.update((parts[0] + "." + parts[1]).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        assertTrue(check.verify(Base64.getUrlDecoder().decode(parts[2])));
    }

    @Test
    void aKmsThatDoesNotAnswerSurfacesAsAnIllegalStateException() throws Exception {
        down = true;
        try {
            IllegalStateException e = assertThrows(
                    IllegalStateException.class,
                    () -> Soap.request(
                            Submission.of(SoapTest.sale()), Instant.now().atOffset(ZoneOffset.UTC), remote()));
            assertEquals("could not sign the message", e.getMessage());
            Throwable cause = e.getCause();
            while (cause != null && !(cause instanceof SignatureException)) cause = cause.getCause();
            assertNotNull(cause, "a SignatureException is in the chain");
            assertEquals("the KMS did not answer", cause.getMessage());
        } finally {
            down = false;
        }
        Soap.request(Submission.of(SoapTest.sale()), Instant.now().atOffset(ZoneOffset.UTC), remote());
    }
}
