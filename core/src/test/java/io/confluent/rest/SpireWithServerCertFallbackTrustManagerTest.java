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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.spiffe.svid.x509svid.X509Svid;
import io.spiffe.workloadapi.X509Source;
import java.math.BigInteger;
import java.net.Socket;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.security.auth.x500.X500Principal;
import org.apache.kafka.common.metrics.KafkaMetric;
import org.apache.kafka.common.metrics.Metrics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SpireWithServerCertFallbackTrustManager}: the order of the SPIRE step and
 * the server-cert fallback, the DNS SAN suffix check, the advertised issuers and the fallback
 * counters.
 *
 * <p>The SPIRE step is a mock here, so only this class's server-cert counters are checked. The
 * SpireSpiffeAllowlistTrustManager counters are covered by its own test, and both sets together
 * by SpireServersideValidationIntegrationTest.
 */
final class SpireWithServerCertFallbackTrustManagerTest {

  private static final int SAN_TYPE_DNS = 2;
  private static final int SAN_TYPE_URI = 6;
  private static final List<String> SUFFIXES = List.of(".confluent.cloud", ".cpdev.cloud");
  private static final List<String> ISSUER_PATTERNS =
      List.of("ISRG", "Internet Security Research Group");

  private static final String METRIC_GROUP = "spire";
  private static final String M_SUCCESS = "server-cert-validation-success-total";
  private static final String M_FAILURE = "server-cert-validation-failure-total";

  private X509ExtendedTrustManager spire;
  private X509ExtendedTrustManager defaults;
  private SSLEngine engine;
  private Metrics metrics;

  @BeforeEach
  void setUp() {
    // Unstubbed trust manager mocks do not throw, so each check passes unless a test stubs a failure.
    spire = mock(X509ExtendedTrustManager.class);
    defaults = mock(X509ExtendedTrustManager.class);
    engine = mock(SSLEngine.class);
    metrics = new Metrics();
  }

  @AfterEach
  void tearDown() {
    metrics.close();
  }

  // ---------------------------------------------------------------------------
  // Step order
  // ---------------------------------------------------------------------------

  @Test
  void acceptedBySpire_skipsServerCertFallback() throws Exception {
    SpireWithServerCertFallbackTrustManager tm = trustManager(spire, true);
    X509Certificate[] chain = chain(dnsCert("broker.us-west-2.aws.confluent.cloud"));

    tm.checkClientTrusted(chain, "RSA", engine);

    verify(spire).checkClientTrusted(chain, "RSA", engine);
    verify(defaults, never()).checkServerTrusted(any(), anyString(), any(SSLEngine.class));
    assertEquals(0.0, counter(M_SUCCESS));
    assertEquals(0.0, counter(M_FAILURE));
  }

  @Test
  void spireFails_confluentServerCertAcceptedByFallback() throws Exception {
    X509Certificate[] chain = chain(dnsCert("*.us-west-2.aws.devel.cpdev.cloud"));
    doThrow(new CertificateException("no SPIFFE ID"))
        .when(spire).checkClientTrusted(chain, "RSA", engine);
    SpireWithServerCertFallbackTrustManager tm = trustManager(spire, true);

    tm.checkClientTrusted(chain, "RSA", engine);

    verify(defaults).checkServerTrusted(chain, "RSA", engine);
    assertEquals(1.0, counter(M_SUCCESS));
    assertEquals(0.0, counter(M_FAILURE));
  }

  @Test
  void spireUnavailable_fallsBackToServerCert() throws Exception {
    X509Certificate[] chain = chain(dnsCert("broker.confluent.cloud"));
    doThrow(new IllegalStateException("SPIRE client not yet available"))
        .when(spire).checkClientTrusted(chain, "RSA", engine);
    SpireWithServerCertFallbackTrustManager tm = trustManager(spire, true);

    tm.checkClientTrusted(chain, "RSA", engine);

    verify(defaults).checkServerTrusted(chain, "RSA", engine);
    assertEquals(1.0, counter(M_SUCCESS));
  }

  @Test
  void noSpireTrustManager_goesStraightToFallback() throws Exception {
    X509Certificate[] chain = chain(dnsCert("broker.confluent.cloud"));
    SpireWithServerCertFallbackTrustManager tm = trustManager(null, true);

    tm.checkClientTrusted(chain, "RSA", engine);

    verify(defaults).checkServerTrusted(chain, "RSA", engine);
    assertEquals(1.0, counter(M_SUCCESS));
  }

  @Test
  void spireFails_fallbackDisabled_rejected() throws Exception {
    X509Certificate[] chain = chain(dnsCert("broker.confluent.cloud"));
    doThrow(new CertificateException("no SPIFFE ID"))
        .when(spire).checkClientTrusted(chain, "RSA", engine);
    SpireWithServerCertFallbackTrustManager tm = trustManager(spire, false);

    assertThrows(CertificateException.class, () -> tm.checkClientTrusted(chain, "RSA", engine));

    verify(defaults, never()).checkServerTrusted(any(), anyString(), any(SSLEngine.class));
    assertEquals(0.0, counter(M_SUCCESS));
    assertEquals(0.0, counter(M_FAILURE));
  }

  // ---------------------------------------------------------------------------
  // Server-cert fallback
  // ---------------------------------------------------------------------------

  @Test
  void nonConfluentSan_rejectedBeforeChainValidation() throws Exception {
    X509Certificate[] chain = chain(dnsCert("attacker.example.com"));
    doThrow(new CertificateException("no SPIFFE ID"))
        .when(spire).checkClientTrusted(chain, "RSA", engine);
    SpireWithServerCertFallbackTrustManager tm = trustManager(spire, true);

    assertThrows(CertificateException.class, () -> tm.checkClientTrusted(chain, "RSA", engine));

    verify(defaults, never()).checkServerTrusted(any(), anyString(), any(SSLEngine.class));
    assertEquals(0.0, counter(M_SUCCESS));
    assertEquals(1.0, counter(M_FAILURE));
  }

  @Test
  void confluentSanButUntrustedChain_rejected() throws Exception {
    X509Certificate[] chain = chain(dnsCert("broker.confluent.cloud"));
    doThrow(new CertificateException("no SPIFFE ID"))
        .when(spire).checkClientTrusted(chain, "RSA", engine);
    doThrow(new CertificateException("PKIX path building failed"))
        .when(defaults).checkServerTrusted(chain, "RSA", engine);
    SpireWithServerCertFallbackTrustManager tm = trustManager(spire, true);

    assertThrows(CertificateException.class, () -> tm.checkClientTrusted(chain, "RSA", engine));

    assertEquals(0.0, counter(M_SUCCESS));
    assertEquals(1.0, counter(M_FAILURE));
  }

  @Test
  void sanSuffixMatch_isCaseInsensitiveAndNeedsTheDot() throws Exception {
    SpireWithServerCertFallbackTrustManager tm = trustManager(null, true);

    assertDoesNotThrow(() ->
        tm.checkClientTrusted(chain(dnsCert("Broker.US-WEST-2.CPDEV.Cloud")), "RSA", engine));
    // "evil-cpdev.cloud" ends with "cpdev.cloud" but not with ".cpdev.cloud".
    assertThrows(CertificateException.class, () ->
        tm.checkClientTrusted(chain(dnsCert("evil-cpdev.cloud")), "RSA", engine));
  }

  @Test
  void onlyDnsSansCount() throws Exception {
    SpireWithServerCertFallbackTrustManager tm = trustManager(null, true);
    X509Certificate uriOnly = certWithSan(SAN_TYPE_URI, "spiffe://x.confluent.cloud/svc");

    assertThrows(CertificateException.class, () ->
        tm.checkClientTrusted(chain(uriOnly), "RSA", engine));
  }

  @Test
  void anyCertificateInTheChainMayCarryTheSan() throws Exception {
    SpireWithServerCertFallbackTrustManager tm = trustManager(null, true);
    X509Certificate leafWithoutSan = mock(X509Certificate.class);
    X509Certificate[] chain = chain(leafWithoutSan, dnsCert("broker.confluent.cloud"));

    assertDoesNotThrow(() -> tm.checkClientTrusted(chain, "RSA", engine));
  }

  @Test
  void socketAndContextlessOverloads_useMatchingDelegateOverloads() throws Exception {
    X509Certificate[] chain = chain(dnsCert("broker.confluent.cloud"));
    Socket socket = mock(Socket.class);
    doThrow(new CertificateException("no SPIFFE ID"))
        .when(spire).checkClientTrusted(chain, "RSA", socket);
    doThrow(new CertificateException("no SPIFFE ID"))
        .when(spire).checkClientTrusted(chain, "RSA");
    SpireWithServerCertFallbackTrustManager tm = trustManager(spire, true);

    tm.checkClientTrusted(chain, "RSA", socket);
    verify(defaults).checkServerTrusted(chain, "RSA", socket);
    verifyNoMoreInteractions(defaults);

    tm.checkClientTrusted(chain, "RSA");
    verify(defaults).checkServerTrusted(chain, "RSA");
    verifyNoMoreInteractions(defaults);
  }

  // ---------------------------------------------------------------------------
  // Revoked certificates
  // ---------------------------------------------------------------------------

  @Test
  void revokedConfluentCert_rejectedBeforeChainValidation() throws Exception {
    X509Certificate leaf = dnsCert("broker.confluent.cloud");
    when(leaf.getIssuerX500Principal())
        .thenReturn(new X500Principal("CN=YR1,O=Let's Encrypt,C=US"));
    when(leaf.getSerialNumber()).thenReturn(new BigInteger("B5F6F3B84479C5E8", 16));
    Set<String> revoked = SpireWithServerCertFallbackTrustManager.parseRevokedCertificateIds(
        "[{\"issuer\":\"cn=yr1,o=let's encrypt,c=us\","
            + "\"serial_numbers\":[\"B5F6F3B84479C5E8\"]}]");
    SpireWithServerCertFallbackTrustManager tm =
        trustManager(null, mock(X509Source.class), true, revoked);

    assertThrows(CertificateException.class,
        () -> tm.checkClientTrusted(chain(leaf), "RSA", engine));

    verify(defaults, never()).checkServerTrusted(any(), anyString(), any(SSLEngine.class));
    assertEquals(1.0, counter(M_FAILURE));
  }

  @Test
  void otherSerialFromSameIssuer_stillAccepted() throws Exception {
    X509Certificate leaf = dnsCert("broker.confluent.cloud");
    when(leaf.getIssuerX500Principal())
        .thenReturn(new X500Principal("CN=YR1,O=Let's Encrypt,C=US"));
    when(leaf.getSerialNumber()).thenReturn(new BigInteger("1234", 16));
    Set<String> revoked = SpireWithServerCertFallbackTrustManager.parseRevokedCertificateIds(
        "[{\"issuer\":\"CN=YR1,O=Let's Encrypt,C=US\",\"serial_numbers\":[\"abcd\"]}]");
    SpireWithServerCertFallbackTrustManager tm =
        trustManager(null, mock(X509Source.class), true, revoked);

    assertDoesNotThrow(() -> tm.checkClientTrusted(chain(leaf), "RSA", engine));
  }

  @Test
  void parseRevokedCertificateIds_emptyMeansNone() {
    assertEquals(Set.of(), SpireWithServerCertFallbackTrustManager.parseRevokedCertificateIds(""));
    assertEquals(Set.of(),
        SpireWithServerCertFallbackTrustManager.parseRevokedCertificateIds(null));
    assertEquals(Set.of(),
        SpireWithServerCertFallbackTrustManager.parseRevokedCertificateIds("[]"));
  }

  @Test
  void parseRevokedCertificateIds_rejectsMalformedValues() {
    for (String json : List.of(
        "not json",
        "{}",
        "[\"x\"]",
        // the camelCase key is not accepted
        "[{\"issuer\":\"CN=R3\",\"serialNumbers\":[\"ab\"]}]",
        "[{\"serial_numbers\":[\"ab\"]}]",
        "[{\"issuer\":\"CN=R3\"}]")) {
      assertThrows(IllegalArgumentException.class,
          () -> SpireWithServerCertFallbackTrustManager.parseRevokedCertificateIds(json), json);
    }
  }

  // ---------------------------------------------------------------------------
  // Advertised issuers
  // ---------------------------------------------------------------------------

  @Test
  void acceptedIssuers_matchingDefaultCasPlusSpireCa() throws Exception {
    X509Certificate isrgX1 =
        caCert("CN=ISRG Root X1,O=Internet Security Research Group,C=US");
    X509Certificate otherCa = caCert("CN=Some Other Root,O=Other CA,C=US");
    when(defaults.getAcceptedIssuers()).thenReturn(new X509Certificate[] {isrgX1, otherCa});
    X509Certificate spireCa = caCert("CN=spire,O=confluent,OU=DOWNSTREAM-1");
    X509Source source = sourceWithChain(mock(X509Certificate.class), spireCa);

    SpireWithServerCertFallbackTrustManager tm = trustManager(spire, source, true);

    assertArrayEquals(new X509Certificate[] {isrgX1, spireCa}, tm.getAcceptedIssuers());
  }

  @Test
  void acceptedIssuers_fallbackDisabled_onlySpireCa() throws Exception {
    X509Certificate isrgX1 =
        caCert("CN=ISRG Root X1,O=Internet Security Research Group,C=US");
    when(defaults.getAcceptedIssuers()).thenReturn(new X509Certificate[] {isrgX1});
    X509Certificate spireCa = caCert("CN=spire,O=confluent,OU=DOWNSTREAM-1");
    X509Source source = sourceWithChain(mock(X509Certificate.class), spireCa);

    SpireWithServerCertFallbackTrustManager tm = trustManager(spire, source, false);

    assertArrayEquals(new X509Certificate[] {spireCa}, tm.getAcceptedIssuers());
  }

  @Test
  void acceptedIssuers_spireUnavailable_onlyMatchingDefaultCas() throws Exception {
    X509Certificate isrgX1 =
        caCert("CN=ISRG Root X1,O=Internet Security Research Group,C=US");
    when(defaults.getAcceptedIssuers()).thenReturn(new X509Certificate[] {isrgX1});
    X509Source source = mock(X509Source.class);
    when(source.getX509Svid()).thenThrow(new IllegalStateException("not ready"));

    SpireWithServerCertFallbackTrustManager tm = trustManager(spire, source, true);

    assertArrayEquals(new X509Certificate[] {isrgX1}, tm.getAcceptedIssuers());
  }

  // ---------------------------------------------------------------------------
  // Metrics
  // ---------------------------------------------------------------------------

  @Test
  void sensorsResolveLazily_whenMetricsAvailableOnlyAfterFirstHandshake() throws Exception {
    // The supplier returns null on the first call (listener not registered yet), metrics after.
    // Metrics can also be null when no Application is bound to the listener; a handshake seen
    // while metrics are null is not counted, but is still validated.
    AtomicReference<Metrics> ref = new AtomicReference<>(null);
    Supplier<Metrics> lazy = () -> {
      Metrics current = ref.get();
      ref.set(metrics);
      return current;
    };
    SpireWithServerCertFallbackTrustManager tm = new SpireWithServerCertFallbackTrustManager(
        null, mock(X509Source.class), defaults, true, SUFFIXES, ISSUER_PATTERNS, Set.of(),
        lazy, Map::of);
    X509Certificate[] chain = chain(dnsCert("broker.confluent.cloud"));

    tm.checkClientTrusted(chain, "RSA", engine);
    assertNull(metrics.metric(metrics.metricName(M_SUCCESS, METRIC_GROUP)),
        "sensors must not be created while metrics is null");

    tm.checkClientTrusted(chain, "RSA", engine);
    assertEquals(1.0, counter(M_SUCCESS), "a handshake after metrics resolve must count");
  }

  @Test
  void nullMetricsSupplier_stillValidates() throws Exception {
    SpireWithServerCertFallbackTrustManager tm = new SpireWithServerCertFallbackTrustManager(
        null, mock(X509Source.class), defaults, true, SUFFIXES, ISSUER_PATTERNS, Set.of(),
        null, null);

    assertDoesNotThrow(() ->
        tm.checkClientTrusted(chain(dnsCert("broker.confluent.cloud")), "RSA", engine));
    assertThrows(CertificateException.class, () ->
        tm.checkClientTrusted(chain(dnsCert("attacker.example.com")), "RSA", engine));
  }

  @Test
  void countersCarrySuppliedTags() throws Exception {
    Map<String, String> tags = Map.of("app", "test");
    SpireWithServerCertFallbackTrustManager tm = new SpireWithServerCertFallbackTrustManager(
        null, mock(X509Source.class), defaults, true, SUFFIXES, ISSUER_PATTERNS, Set.of(),
        () -> metrics, () -> tags);

    tm.checkClientTrusted(chain(dnsCert("broker.confluent.cloud")), "RSA", engine);

    KafkaMetric metric =
        (KafkaMetric) metrics.metric(metrics.metricName(M_SUCCESS, METRIC_GROUP, tags));
    assertNotNull(metric, "counter must be registered with the supplied tags");
    assertEquals(1.0, ((Number) metric.metricValue()).doubleValue());
  }

  // ---------------------------------------------------------------------------
  // Fixtures / helpers
  // ---------------------------------------------------------------------------

  private SpireWithServerCertFallbackTrustManager trustManager(
      X509ExtendedTrustManager spireTrustManager, boolean fallbackEnabled) {
    return trustManager(spireTrustManager, mock(X509Source.class), fallbackEnabled);
  }

  private SpireWithServerCertFallbackTrustManager trustManager(
      X509ExtendedTrustManager spireTrustManager, X509Source source, boolean fallbackEnabled) {
    return trustManager(spireTrustManager, source, fallbackEnabled, Set.of());
  }

  private SpireWithServerCertFallbackTrustManager trustManager(
      X509ExtendedTrustManager spireTrustManager, X509Source source, boolean fallbackEnabled,
      Set<String> revokedIds) {
    return new SpireWithServerCertFallbackTrustManager(spireTrustManager, source, defaults,
        fallbackEnabled, SUFFIXES, ISSUER_PATTERNS, revokedIds, () -> metrics, Map::of);
  }

  // Only this class's server-cert counters: the SPIRE step is a mock, so the
  // SpireSpiffeAllowlistTrustManager counters are checked in the integration test instead.
  private double counter(String name) {
    KafkaMetric metric = (KafkaMetric) metrics.metric(metrics.metricName(name, METRIC_GROUP));
    return metric == null ? 0.0 : ((Number) metric.metricValue()).doubleValue();
  }

  private static X509Certificate[] chain(X509Certificate... certs) {
    return certs;
  }

  private static X509Certificate dnsCert(String dnsName) throws Exception {
    return certWithSan(SAN_TYPE_DNS, dnsName);
  }

  private static X509Certificate certWithSan(int sanType, String value) throws Exception {
    X509Certificate cert = mock(X509Certificate.class);
    List<Object> san = new ArrayList<>();
    san.add(sanType);
    san.add(value);
    when(cert.getSubjectAlternativeNames()).thenReturn(Collections.singletonList(san));
    return cert;
  }

  private static X509Certificate caCert(String subjectDn) {
    X509Certificate cert = mock(X509Certificate.class);
    when(cert.getSubjectX500Principal()).thenReturn(new X500Principal(subjectDn));
    return cert;
  }

  private static X509Source sourceWithChain(X509Certificate... chain) {
    X509Svid svid = mock(X509Svid.class);
    when(svid.getChain()).thenReturn(List.of(chain));
    X509Source source = mock(X509Source.class);
    when(source.getX509Svid()).thenReturn(svid);
    return source;
  }
}
