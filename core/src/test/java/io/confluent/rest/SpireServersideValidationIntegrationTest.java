/*
 * Copyright 2026 Confluent Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.confluent.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.spiffe.bundle.x509bundle.X509Bundle;
import io.spiffe.spiffeid.SpiffeId;
import io.spiffe.spiffeid.TrustDomain;
import io.spiffe.svid.x509svid.X509Svid;
import io.spiffe.workloadapi.X509Source;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Configurable;
import jakarta.ws.rs.core.MediaType;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509TrustManager;
import javax.security.auth.x500.X500Principal;
import org.apache.kafka.common.config.types.Password;
import org.apache.kafka.common.metrics.Metrics;
import org.apache.kafka.test.TestSslUtils;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.eclipse.jetty.server.Server;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Real TLS handshakes against a REST listener with SPIRE server-side validation and the
 * server-cert fallback. SPIRE is faked with a self-made CA bundle; the fallback trusts a test
 * "public" CA from the configured truststore, so the test does not depend on the JVM's CAs.
 */
public class SpireServersideValidationIntegrationTest {

  private static final String TRUST_DOMAIN = "example.org";
  private static final String SPIFFE_ID = "spiffe://" + TRUST_DOMAIN + "/ns/prod/workload";
  private static final String OTHER_SPIFFE_ID = "spiffe://" + TRUST_DOMAIN + "/ns/dev/workload";
  private static final String ALLOWLIST = "spiffe://" + TRUST_DOMAIN + "/ns/prod/.*";
  private static final String SPIRE_CA_DN = "CN=SPIRE Test CA,O=SPIRE";
  private static final String PUBLIC_CA_DN = "CN=Test ISRG Root,O=Internet Security Research Group";
  private static final String ALGORITHM = "SHA256withRSA";
  private static final Password PASSWORD = new Password("test-password");

  private static X509Source spire;
  private static File keyStore;
  private static File trustStore;
  private static String revoked;
  private static X500Principal spireCaSubject;
  private static X500Principal publicCaSubject;
  private static StartedApp requested;
  private static StartedApp required;
  private static StartedApp allowlisted;

  private static ClientCert svid;
  private static ClientCert otherSvid;
  private static ClientCert confluentServerCert;
  private static ClientCert nonConfluentServerCert;
  private static ClientCert revokedConfluentServerCert;
  private static ClientCert forgedSvid;

  @BeforeAll
  public static void setUp() throws Exception {
    KeyPair spireCaKey = TestSslUtils.generateKeyPair("RSA");
    X509Certificate spireCa = caCert(SPIRE_CA_DN, spireCaKey);
    KeyPair publicCaKey = TestSslUtils.generateKeyPair("RSA");
    X509Certificate publicCa = caCert(PUBLIC_CA_DN, publicCaKey);
    spireCaSubject = spireCa.getSubjectX500Principal();
    publicCaSubject = publicCa.getSubjectX500Principal();

    svid = clientCert(SPIRE_CA_DN, spireCaKey, uri(SPIFFE_ID), KeyPurposeId.id_kp_clientAuth);
    // A valid SVID from the same trust domain, outside the allowlist.
    otherSvid = clientCert(SPIRE_CA_DN, spireCaKey, uri(OTHER_SPIFFE_ID),
        KeyPurposeId.id_kp_clientAuth);
    // Server certificates (serverAuth EKU only) from a public CA, as used for client auth.
    confluentServerCert = clientCert(PUBLIC_CA_DN, publicCaKey,
        dns("broker.us-west-2.aws.confluent.cloud"), KeyPurposeId.id_kp_serverAuth);
    nonConfluentServerCert = clientCert(PUBLIC_CA_DN, publicCaKey,
        dns("attacker.example.com"), KeyPurposeId.id_kp_serverAuth);
    revokedConfluentServerCert = clientCert(PUBLIC_CA_DN, publicCaKey,
        dns("revoked.confluent.cloud"), KeyPurposeId.id_kp_serverAuth);
    // Self-signed, with the SPIFFE ID of a real workload.
    KeyPair forgedKey = TestSslUtils.generateKeyPair("RSA");
    forgedSvid = new ClientCert(forgedKey, sign(new X500Name("O=SPIRE"), forgedKey,
        new X500Name("O=SPIRE"), forgedKey, false, uri(SPIFFE_ID),
        KeyPurposeId.id_kp_clientAuth));

    spire = fakeSpire(spireCa);

    KeyPair serverKey = TestSslUtils.generateKeyPair("RSA");
    X509Certificate serverCert = new TestSslUtils.CertificateBuilder(30, ALGORITHM)
        .sanDnsNames("localhost")
        .generate("CN=localhost", serverKey);
    keyStore = tempFile("server-keystore", ".p12");
    TestSslUtils.createKeyStore(keyStore.getPath(), PASSWORD, PASSWORD, "server",
        serverKey.getPrivate(), serverCert);
    trustStore = tempFile("server-truststore", ".jks");
    TestSslUtils.createTrustStore(trustStore.getPath(), PASSWORD, Map.of("public-ca", publicCa));

    revoked = String.format("[{\"issuer\":\"%s\",\"serial_numbers\":[\"%s\"]}]",
        publicCa.getSubjectX500Principal().getName(),
        revokedConfluentServerCert.cert.getSerialNumber().toString(16));

    requested = startApp(RestConfig.SSL_CLIENT_AUTHENTICATION_REQUESTED);
    required = startApp(RestConfig.SSL_CLIENT_AUTHENTICATION_REQUIRED);
    allowlisted = startApp(RestConfig.SSL_CLIENT_AUTHENTICATION_REQUESTED, ALLOWLIST);
  }

  @AfterAll
  public static void tearDown() throws Exception {
    // A server is null if setUp failed before starting it.
    for (StartedApp started : new StartedApp[] {requested, required, allowlisted}) {
      if (started != null) {
        started.server.stop();
        started.server.join();
      }
    }
  }

  // ---------------------------------------------------------------------------
  // REQUESTED
  // ---------------------------------------------------------------------------

  @Test
  public void requested_noClientCertificateIsServed() throws Exception {
    assertEquals(200, call(requested.server, null));
  }

  @Test
  public void requested_svidIsAcceptedBySpire() throws Exception {
    assertEquals(200, call(requested.server, svid));
  }

  @Test
  public void requested_confluentServerCertIsAcceptedByFallback() throws Exception {
    assertEquals(200, call(requested.server, confluentServerCert));
  }

  @Test
  public void requested_nonConfluentServerCertIsRefused() {
    assertRefusedByFallback(requested, nonConfluentServerCert);
  }

  @Test
  public void requested_revokedServerCertIsRefused() {
    assertRefusedByFallback(requested, revokedConfluentServerCert);
  }

  @Test
  public void requested_forgedSvidIsRefused() {
    // A certificate that fails SPIRE always goes on to the fallback, which then refuses it
    // (no DNS SAN), so the fallback failure counter moves for an SVID too.
    assertRefusedByFallback(requested, forgedSvid);
  }

  // ---------------------------------------------------------------------------
  // REQUIRED
  // ---------------------------------------------------------------------------

  @Test
  public void required_noClientCertificateIsRefused() {
    // Refused by the TLS stack for a missing certificate: the trust manager never runs.
    double before = fallbackFailures(required);
    assertThrows(IOException.class, () -> call(required.server, null));
    assertEquals(before, fallbackFailures(required));
  }

  @Test
  public void required_svidIsAcceptedBySpire() throws Exception {
    assertEquals(200, call(required.server, svid));
  }

  @Test
  public void required_confluentServerCertIsAcceptedByFallback() throws Exception {
    assertEquals(200, call(required.server, confluentServerCert));
  }

  @Test
  public void required_nonConfluentServerCertIsRefused() {
    assertRefusedByFallback(required, nonConfluentServerCert);
  }

  // ---------------------------------------------------------------------------
  // SPIFFE ID allowlist
  // ---------------------------------------------------------------------------

  @Test
  public void allowlist_matchingSvidIsAccepted() throws Exception {
    assertEquals(200, call(allowlisted.server, svid));
  }

  @Test
  public void allowlist_otherSvidIsRefused() {
    double rejectsBefore = spireCounter(allowlisted.app.getMetrics(),
        "spiffe-allowlist-reject-total");
    // An SVID refused by SPIRE goes on to the fallback, which refuses it too (no DNS SAN).
    assertRefusedByFallback(allowlisted, otherSvid);
    assertEquals(rejectsBefore + 1, spireCounter(allowlisted.app.getMetrics(),
        "spiffe-allowlist-reject-total"));
  }

  // ---------------------------------------------------------------------------
  // CertificateRequest
  // ---------------------------------------------------------------------------

  // Java clients only send a certificate whose issuer is listed here, so a missing CA makes
  // them silently send none.
  @Test
  public void certificateRequestListsPublicCaAndSpireCa() throws Exception {
    assertEquals(
        Set.of(publicCaSubject, spireCaSubject),
        advertisedIssuers(requested.server, svid));
  }

  // ---------------------------------------------------------------------------
  // Metrics: both steps record into the listener's "spire" group
  // ---------------------------------------------------------------------------

  @Test
  public void spireAndServerCertCountersAreRecordedTogether() throws Exception {
    // A server of its own, so that the other tests do not change the counts.
    StartedApp started = startApp(RestConfig.SSL_CLIENT_AUTHENTICATION_REQUESTED);
    try {
      call(started.server, svid);
      call(started.server, confluentServerCert);
      assertThrows(IOException.class, () -> call(started.server, nonConfluentServerCert));

      Metrics metrics = started.app.getMetrics();
      // SpireSpiffeAllowlistTrustManager (step 1): the SVID passes; both server certificates
      // fail SPIRE before the fallback runs.
      assertEquals(1.0, spireCounter(metrics, "spire-handshake-success-total"));
      assertEquals(2.0, spireCounter(metrics, "spire-handshake-failure-total"));
      // SpireWithServerCertFallbackTrustManager (step 2).
      assertEquals(1.0, spireCounter(metrics, "server-cert-validation-success-total"));
      assertEquals(1.0, spireCounter(metrics, "server-cert-validation-failure-total"));
    } finally {
      started.server.stop();
      started.server.join();
    }
  }

  // The client may see the alert or, if its request write races the server closing the
  // connection, a broken pipe; either way it is an IOException. The server-side counter shows
  // that the certificate itself was refused, not that the connection failed for another reason.
  private static void assertRefusedByFallback(StartedApp app, ClientCert clientCert) {
    double before = fallbackFailures(app);
    assertThrows(IOException.class, () -> call(app.server, clientCert));
    assertEquals(before + 1, fallbackFailures(app));
  }

  private static double fallbackFailures(StartedApp app) {
    return spireCounter(app.app.getMetrics(), "server-cert-validation-failure-total");
  }

  private static double spireCounter(Metrics metrics, String name) {
    return metrics.metrics().entrySet().stream()
        .filter(e -> e.getKey().group().equals("spire") && e.getKey().name().equals(name))
        .mapToDouble(e -> ((Number) e.getValue().metricValue()).doubleValue())
        .sum();
  }

  // ---------------------------------------------------------------------------
  // Server and client setup
  // ---------------------------------------------------------------------------

  private static final class StartedApp {
    private final TestApp app;
    private final Server server;

    private StartedApp(TestApp app, Server server) {
      this.app = app;
      this.server = server;
    }
  }

  private static StartedApp startApp(String clientAuthentication) throws Exception {
    return startApp(clientAuthentication, null);
  }

  private static StartedApp startApp(String clientAuthentication, String acceptedSpiffeIds)
      throws Exception {
    Properties props = new Properties();
    props.setProperty(RestConfig.LISTENERS_CONFIG, "https://localhost:0");
    props.setProperty(RestConfig.SNI_HOST_CHECK_ENABLED_CONFIG, "false");
    props.setProperty(RestConfig.SSL_KEYSTORE_LOCATION_CONFIG, keyStore.getPath());
    props.setProperty(RestConfig.SSL_KEYSTORE_TYPE_CONFIG, "PKCS12");
    props.setProperty(RestConfig.SSL_KEYSTORE_PASSWORD_CONFIG, PASSWORD.value());
    props.setProperty(RestConfig.SSL_KEY_PASSWORD_CONFIG, PASSWORD.value());
    props.setProperty(RestConfig.SSL_TRUSTSTORE_LOCATION_CONFIG, trustStore.getPath());
    props.setProperty(RestConfig.SSL_TRUSTSTORE_TYPE_CONFIG, "JKS");
    props.setProperty(RestConfig.SSL_TRUSTSTORE_PASSWORD_CONFIG, PASSWORD.value());
    props.setProperty(RestConfig.SSL_CLIENT_AUTHENTICATION_CONFIG, clientAuthentication);
    props.setProperty(RestConfig.SSL_SPIRE_ENABLED_CONFIG, "true");
    props.setProperty(RestConfig.SSL_SPIRE_SERVERSIDE_VALIDATION_ENABLED_CONFIG, "true");
    props.setProperty(
        RestConfig.SSL_MTLS_USE_SERVER_CERT_FOR_CLIENT_AUTH_SERVERSIDE_ENABLED_CONFIG, "true");
    props.setProperty(RestConfig.SSL_MTLS_SERVER_CERT_SAN_SUFFIXES_CONFIG, ".confluent.cloud");
    props.setProperty(RestConfig.SSL_SECURITY_REVOKED_CERTIFICATE_IDS_CONFIG, revoked);
    if (acceptedSpiffeIds != null) {
      props.setProperty(RestConfig.SSL_SPIRE_ACCEPTED_SPIFFE_ID_PATTERNS_CONFIG, acceptedSpiffeIds);
    }

    TestApp app = new TestApp(new TestRestConfig(props), spire);
    Server server = app.createServer();
    server.start();
    return new StartedApp(app, server);
  }

  // Returns the HTTP status; a refused client certificate surfaces as an IOException.
  private static int call(Server server, ClientCert clientCert) throws Exception {
    return callWith(server, clientCert == null ? null : keyManager(clientCert));
  }

  // The CAs the server lists in its CertificateRequest, as a Java client sees them.
  private static Set<X500Principal> advertisedIssuers(Server server, ClientCert clientCert)
      throws Exception {
    AlwaysSendClientCert keyManager = keyManager(clientCert);
    callWith(server, keyManager);
    assertNotNull(keyManager.advertisedIssuers, "the server sent no CertificateRequest");
    return Arrays.stream(keyManager.advertisedIssuers)
        .map(issuer -> new X500Principal(issuer.getName()))
        .collect(Collectors.toSet());
  }

  private static AlwaysSendClientCert keyManager(ClientCert clientCert) throws Exception {
    KeyStore keyStore = KeyStore.getInstance("PKCS12");
    keyStore.load(null, null);
    keyStore.setKeyEntry("client", clientCert.keyPair.getPrivate(),
        PASSWORD.value().toCharArray(), new Certificate[] {clientCert.cert});
    KeyManagerFactory kmf =
        KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    kmf.init(keyStore, PASSWORD.value().toCharArray());
    return new AlwaysSendClientCert((X509ExtendedKeyManager) kmf.getKeyManagers()[0]);
  }

  private static int callWith(Server server, AlwaysSendClientCert keyManager) throws Exception {
    KeyManager[] keyManagers = keyManager == null ? null : new KeyManager[] {keyManager};
    SSLContext sslContext = SSLContext.getInstance("TLS");
    // The client does not check the server certificate: only client authentication is tested.
    sslContext.init(keyManagers, new TrustManager[] {new TrustAllServers()}, new SecureRandom());

    // A plain socket rather than HttpsURLConnection, which retries a failed GET and so would
    // run a second handshake.
    URI uri = server.getURI();
    try (SSLSocket socket = (SSLSocket) sslContext.getSocketFactory()
        .createSocket(uri.getHost(), uri.getPort())) {
      socket.setSoTimeout((int) TimeUnit.SECONDS.toMillis(30));
      socket.startHandshake();
      OutputStream out = socket.getOutputStream();
      out.write(("GET /hello HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
          .getBytes(StandardCharsets.US_ASCII));
      out.flush();
      // With TLS 1.3 the client finishes its handshake before the server checks the certificate,
      // so a refusal surfaces here on the first read, or as a broken pipe on the write above.
      String statusLine = new BufferedReader(
          new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)).readLine();
      if (statusLine == null) {
        throw new IOException("Connection closed without a response");
      }
      return Integer.parseInt(statusLine.split(" ")[1]);
    }
  }

  private static X509Source fakeSpire(X509Certificate spireCa) throws Exception {
    X509Bundle bundle = new X509Bundle(TrustDomain.parse(TRUST_DOMAIN), Set.of(spireCa));
    // The broker's own SVID. 8899 presents the keystore certificate, not this one; it is only
    // read for the SPIRE CA listed in the CertificateRequest, and for logging.
    X509Svid brokerSvid = mock(X509Svid.class);
    when(brokerSvid.getSpiffeId()).thenReturn(
        SpiffeId.parse("spiffe://" + TRUST_DOMAIN + "/v2/aws/us-west-2/k8s-abc/pkc-abc/mixed"));
    when(brokerSvid.getChain()).thenReturn(List.of(spireCa));
    X509Source source = mock(X509Source.class);
    when(source.getX509Svid()).thenReturn(brokerSvid);
    when(source.getBundleForTrustDomain(TrustDomain.parse(TRUST_DOMAIN))).thenReturn(bundle);
    return source;
  }

  // ---------------------------------------------------------------------------
  // Certificates
  // ---------------------------------------------------------------------------

  private static final class ClientCert {
    private final KeyPair keyPair;
    private final X509Certificate cert;

    private ClientCert(KeyPair keyPair, X509Certificate cert) {
      this.keyPair = keyPair;
      this.cert = cert;
    }
  }

  private static X509Certificate caCert(String dn, KeyPair key) throws Exception {
    return sign(new X500Name(dn), key, new X500Name(dn), key, true, null, null);
  }

  private static ClientCert clientCert(String issuerDn, KeyPair issuerKey, GeneralName san,
      KeyPurposeId extendedKeyUsage) throws Exception {
    KeyPair key = TestSslUtils.generateKeyPair("RSA");
    return new ClientCert(key, sign(new X500Name("O=Test Client"), key,
        new X500Name(issuerDn), issuerKey, false, san, extendedKeyUsage));
  }

  private static X509Certificate sign(X500Name subject, KeyPair subjectKey, X500Name issuer,
      KeyPair issuerKey, boolean isCa, GeneralName san, KeyPurposeId extendedKeyUsage)
      throws Exception {
    long now = System.currentTimeMillis();
    X509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(issuer,
        new BigInteger(64, new SecureRandom()), new Date(now - TimeUnit.DAYS.toMillis(1)),
        new Date(now + TimeUnit.DAYS.toMillis(1)), subject, subjectKey.getPublic());
    builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(isCa));
    if (san != null) {
      builder.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(san));
    }
    if (extendedKeyUsage != null) {
      builder.addExtension(Extension.extendedKeyUsage, false,
          new ExtendedKeyUsage(extendedKeyUsage));
    }
    return new JcaX509CertificateConverter().getCertificate(
        builder.build(new JcaContentSignerBuilder(ALGORITHM).build(issuerKey.getPrivate())));
  }

  private static GeneralName dns(String name) {
    return new GeneralName(GeneralName.dNSName, name);
  }

  private static GeneralName uri(String uri) {
    return new GeneralName(GeneralName.uniformResourceIdentifier, uri);
  }

  private static File tempFile(String prefix, String suffix) throws IOException {
    File file = Files.createTempFile(prefix, suffix).toFile();
    file.deleteOnExit();
    return file;
  }

  // A Java client only sends a certificate whose issuer is in the server's CertificateRequest, and
  // silently sends none otherwise. Always send it, so that the server has to reject certificates
  // from unlisted issuers itself.
  private static final class AlwaysSendClientCert extends X509ExtendedKeyManager {
    private final X509ExtendedKeyManager delegate;
    // The CAs from the server's CertificateRequest, recorded but not used to pick the cert.
    private volatile Principal[] advertisedIssuers;

    AlwaysSendClientCert(X509ExtendedKeyManager delegate) {
      this.delegate = delegate;
    }

    @Override
    public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
      advertisedIssuers = issuers;
      return "client";
    }

    @Override
    public String chooseEngineClientAlias(String[] keyType, Principal[] issuers,
        SSLEngine engine) {
      return "client";
    }

    @Override
    public String[] getClientAliases(String keyType, Principal[] issuers) {
      return new String[] {"client"};
    }

    @Override
    public X509Certificate[] getCertificateChain(String alias) {
      return delegate.getCertificateChain(alias);
    }

    @Override
    public PrivateKey getPrivateKey(String alias) {
      return delegate.getPrivateKey(alias);
    }

    @Override
    public String[] getServerAliases(String keyType, Principal[] issuers) {
      return delegate.getServerAliases(keyType, issuers);
    }

    @Override
    public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
      return delegate.chooseServerAlias(keyType, issuers, socket);
    }
  }

  private static final class TrustAllServers implements X509TrustManager {
    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType) {
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType) {
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
      return new X509Certificate[0];
    }
  }

  private static class TestApp extends Application<TestRestConfig> {
    TestApp(TestRestConfig config, X509Source x509Source) {
      super(config, x509Source);
    }

    @Override
    public void setupResources(Configurable<?> config, TestRestConfig appConfig) {
      config.register(HelloResource.class);
    }
  }

  @Path("/")
  @Produces(MediaType.TEXT_PLAIN)
  public static class HelloResource {
    @GET
    @Path("/hello")
    public String hello() {
      return "hello";
    }
  }
}
