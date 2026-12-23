/*
 * Copyright 2024 Confluent Inc.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.confluent.rest;

import io.spiffe.workloadapi.X509Source;
import org.apache.kafka.common.config.ConfigException;
import org.apache.kafka.common.config.types.Password;
import org.apache.kafka.common.errors.InvalidConfigurationException;
import org.apache.kafka.test.TestUtils;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

import javax.net.ssl.TrustManager;
import java.io.FileWriter;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Non-FIPS specific tests for SslFactory, please see SslFactoryFipsTest for FIPS tests.
 * Please also keep tests in this class in sync with SslFactoryFipsTest.
 */
public class SslFactoryTest {
  protected String CA1;
  protected String CA2;
  protected String CERTCHAIN;
  protected String KEY;
  protected String ENCRYPTED_KEY;
  private static final String PEM_TYPE = "PEM";
  private static final Password KEY_PASSWORD = new Password("key-password");

  protected RestConfig config;

  @BeforeEach
  public void setUp() {
    try {
      Path path = Paths.get(Objects.requireNonNull(
          SslFactory.class.getClassLoader().getResource("certs/cert1.pem").toURI()));
      CA1 = new String(Files.readAllBytes(path));

      path = Paths.get(Objects.requireNonNull(
          SslFactory.class.getClassLoader().getResource("certs/cert2.pem").toURI()));
      CA2 = new String(Files.readAllBytes(path));

      path = Paths.get(Objects.requireNonNull(
          SslFactory.class.getClassLoader().getResource("certs/privkey_non_enc.pem").toURI()));
      KEY = new String(Files.readAllBytes(path));

      path = Paths.get(Objects.requireNonNull(
          SslFactory.class.getClassLoader().getResource("certs/privkey_enc.pem").toURI()));
      ENCRYPTED_KEY = new String(Files.readAllBytes(path));

      path = Paths.get(Objects.requireNonNull(
          SslFactory.class.getClassLoader().getResource("certs/cert_chain.pem").toURI()));
      CERTCHAIN = new String(Files.readAllBytes(path));
    } catch (Exception e) {
      e.printStackTrace();
    }
  }

  protected String getEncryptedKey() {
    return ENCRYPTED_KEY;
  }

  protected Password getKeyPassword() {
    return KEY_PASSWORD;
  }

  protected void setConfigs(Map<String, String> configs) {
    config = new RestConfig(RestConfig.baseConfigDef(), configs);
  }

  protected String getKeyStoreType() {
    return SslFactoryPemHelper.NONFIPS_KEYSTORE_TYPE;
  }

  @Test
  public void testPemKeyStoreSuccessKeyNoPassword() throws Exception {
    Map<String, String> rawConfig = new HashMap<>();
    rawConfig.put(RestConfig.SSL_KEYSTORE_LOCATION_CONFIG, asFile(asString(KEY, CERTCHAIN)));
    rawConfig.put(RestConfig.SSL_KEYSTORE_TYPE_CONFIG, PEM_TYPE);
    setConfigs(rawConfig);
    SslContextFactory factory = SslFactory.createSslContextFactory(new SslConfig(config));
    Assertions.assertNotNull(factory.getKeyStore());
    Assertions.assertEquals(getKeyStoreType(), factory.getKeyStore().getType());
    verifyKeyStore(factory.getKeyStore(), null);
  }

  @Test
  public void testPemKeyStoreSuccessKeyPassword() throws Exception {
    Map<String, String> rawConfig = new HashMap<>();
    rawConfig.put(RestConfig.SSL_KEYSTORE_LOCATION_CONFIG, asFile(asString(getEncryptedKey(), CERTCHAIN)));
    rawConfig.put(RestConfig.SSL_KEYSTORE_TYPE_CONFIG, PEM_TYPE);
    if (getKeyPassword() != null) {
      rawConfig.put(RestConfig.SSL_KEY_PASSWORD_CONFIG, getKeyPassword().value());
    }
    setConfigs(rawConfig);
    SslContextFactory factory = SslFactory.createSslContextFactory(new SslConfig(config));
    Assertions.assertNotNull(factory.getKeyStore());
    Assertions.assertEquals(getKeyStoreType(), factory.getKeyStore().getType());
    verifyKeyStore(factory.getKeyStore(), getKeyPassword());
  }

  @Test
  public void testBadPemKeyStoreFailure() throws Exception {
    Map<String, String> rawConfig = new HashMap<>();
    rawConfig.put(RestConfig.SSL_KEYSTORE_LOCATION_CONFIG, asFile(asString(KEY)));
    rawConfig.put(RestConfig.SSL_KEYSTORE_TYPE_CONFIG, PEM_TYPE);
    setConfigs(rawConfig);
    Assertions.assertThrows(InvalidConfigurationException.class, () -> SslFactory.createSslContextFactory(new SslConfig(config)));
  }

  @Test
  public void testPemKeyStoreReload() throws Exception {
    Map<String, String> rawConfig = new HashMap<>();
    String storeLocation = asFile(asString(getEncryptedKey(), CERTCHAIN));
    rawConfig.put(RestConfig.SSL_KEYSTORE_LOCATION_CONFIG, storeLocation);
    rawConfig.put(RestConfig.SSL_KEYSTORE_TYPE_CONFIG, PEM_TYPE);
    if (getKeyPassword() != null) {
      rawConfig.put(RestConfig.SSL_KEY_PASSWORD_CONFIG, getKeyPassword().value());
    }
    rawConfig.put(RestConfig.SSL_KEYSTORE_RELOAD_CONFIG, "true");
    setConfigs(rawConfig);
    SslContextFactory factory = SslFactory.createSslContextFactory(new SslConfig(config));
    Assertions.assertNotNull(factory.getKeyStore());
    Assertions.assertEquals(getKeyStoreType(), factory.getKeyStore().getType());
    verifyKeyStore(factory.getKeyStore(), getKeyPassword());

    TestUtils.waitForCondition(() -> !SslFactory.lastLoadFailure().isPresent(), "could not load keystore");

    // rewrite file (invalid)
    try (FileWriter writer = new FileWriter(storeLocation)) {
      writer.write(asString(KEY, CERTCHAIN));
      writer.flush();
    }

    // rewrite file (valid)
    try (FileWriter writer = new FileWriter(storeLocation)) {
      writer.write(asString(getEncryptedKey(), CERTCHAIN));
      writer.flush();
    }

    TestUtils.waitForCondition(() -> !SslFactory.lastLoadFailure().isPresent(), "keystore not loaded unexpectedly");

    verifyKeyStore(factory.getKeyStore(), getKeyPassword());
  }

  @Test
  public void testPemTrustStoreSuccessSingleCert() throws Exception {
    Map<String, String> rawConfig = new HashMap<>();
    rawConfig.put(RestConfig.SSL_TRUSTSTORE_LOCATION_CONFIG, asFile(asString(CA1)));
    rawConfig.put(RestConfig.SSL_TRUSTSTORE_TYPE_CONFIG, PEM_TYPE);
    setConfigs(rawConfig);
    SslContextFactory factory = SslFactory.createSslContextFactory(new SslConfig(config));
    Assertions.assertNotNull(factory.getTrustStore());
    Assertions.assertEquals(getKeyStoreType(), factory.getTrustStore().getType());
  }

  @Test
  public void testPemTrustStoreSuccessMultiCert() throws Exception {
    Map<String, String> rawConfig = new HashMap<>();
    rawConfig.put(RestConfig.SSL_TRUSTSTORE_LOCATION_CONFIG, asFile(asString(CA1, CA2)));
    rawConfig.put(RestConfig.SSL_TRUSTSTORE_TYPE_CONFIG, PEM_TYPE);
    setConfigs(rawConfig);
    SslContextFactory factory = SslFactory.createSslContextFactory(new SslConfig(config));
    Assertions.assertNotNull(factory.getTrustStore());
    Assertions.assertEquals(getKeyStoreType(), factory.getTrustStore().getType());
  }

  @Test
  public void testBadPemTrustStoreFailure() throws Exception {
    Map<String, String> rawConfig = new HashMap<>();
    rawConfig.put(RestConfig.SSL_TRUSTSTORE_LOCATION_CONFIG, asFile(asString(KEY)));
    rawConfig.put(RestConfig.SSL_TRUSTSTORE_TYPE_CONFIG, PEM_TYPE);
    setConfigs(rawConfig);
    Assertions.assertThrows(InvalidConfigurationException.class, () -> SslFactory.createSslContextFactory(new SslConfig(config)));
  }

  @Test
  public void testSpireTrustOnlyUsesKeystoreKeyManagerAndSpireOptionalTrustManager()
      throws Exception {
    Map<String, String> rawConfig = new HashMap<>();
    rawConfig.put(RestConfig.SSL_KEYSTORE_LOCATION_CONFIG, asFile(asString(KEY, CERTCHAIN)));
    rawConfig.put(RestConfig.SSL_KEYSTORE_TYPE_CONFIG, PEM_TYPE);
    rawConfig.put(RestConfig.SSL_SPIRE_ENABLED_CONFIG, "true");
    rawConfig.put(RestConfig.SSL_SPIRE_TRUST_ONLY_ENABLED_CONFIG, "true");
    setConfigs(rawConfig);

    X509Source mockSource = Mockito.mock(X509Source.class);
    SslContextFactory factory =
        SslFactory.createSslContextFactory(new SslConfig(config), mockSource);

    Assertions.assertNotNull(factory.getKeyStore());
    Assertions.assertEquals(getKeyStoreType(), factory.getKeyStore().getType());

    Assertions.assertNotEquals(SslContextFactory.Server.class, factory.getClass(),
        "Trust-only mode should return an anonymous SslContextFactory.Server subclass");

    Method getTrustManagers = SslContextFactory.class.getDeclaredMethod(
        "getTrustManagers", KeyStore.class, Collection.class);
    getTrustManagers.setAccessible(true);
    TrustManager[] tms = (TrustManager[]) getTrustManagers.invoke(factory, null, null);
    Assertions.assertNotNull(tms);
    Assertions.assertTrue(tms.length > 0, "Expected at least one TrustManager");
    Assertions.assertTrue(tms[0] instanceof SpireOptionalTrustManager,
        "Expected SpireOptionalTrustManager, got: " + tms[0].getClass().getName());
  }

  @Test
  public void testSpireTrustOnlyRejectsRequiredClientAuth() throws Exception {
    Map<String, String> rawConfig = new HashMap<>();
    rawConfig.put(RestConfig.SSL_KEYSTORE_LOCATION_CONFIG, asFile(asString(KEY, CERTCHAIN)));
    rawConfig.put(RestConfig.SSL_KEYSTORE_TYPE_CONFIG, PEM_TYPE);
    rawConfig.put(RestConfig.SSL_SPIRE_ENABLED_CONFIG, "true");
    rawConfig.put(RestConfig.SSL_SPIRE_TRUST_ONLY_ENABLED_CONFIG, "true");
    rawConfig.put(RestConfig.SSL_CLIENT_AUTHENTICATION_CONFIG,
        RestConfig.SSL_CLIENT_AUTHENTICATION_REQUIRED);
    setConfigs(rawConfig);

    X509Source mockSource = Mockito.mock(X509Source.class);
    Assertions.assertThrows(ConfigException.class,
        () -> SslFactory.createSslContextFactory(new SslConfig(config), mockSource));
  }

  // The trust-only subclass must only be installed when BOTH ssl.spire.enabled and
  // ssl.spire.trust.only.enabled are true. Either flag being false keeps the base
  // SslContextFactory.Server: spire=false skips the SPIRE block entirely, while
  // spire=true/trust-only=false takes the full-SPIRE path (mutates the base instance).
  @ParameterizedTest(name = "spire.enabled={0}, trust.only.enabled={1}")
  @CsvSource({
      "false, true",
      "false,  false",
      "true,  false"
  })
  public void testTrustOnlySubclassNotUsedWhenTrustOnlyInactive(
      boolean spireEnabled, boolean trustOnlyEnabled) throws Exception {
    Map<String, String> rawConfig = new HashMap<>();
    rawConfig.put(RestConfig.SSL_KEYSTORE_LOCATION_CONFIG, asFile(asString(KEY, CERTCHAIN)));
    rawConfig.put(RestConfig.SSL_KEYSTORE_TYPE_CONFIG, PEM_TYPE);
    rawConfig.put(RestConfig.SSL_SPIRE_ENABLED_CONFIG, String.valueOf(spireEnabled));
    rawConfig.put(RestConfig.SSL_SPIRE_TRUST_ONLY_ENABLED_CONFIG, String.valueOf(trustOnlyEnabled));
    setConfigs(rawConfig);

    X509Source mockSource = Mockito.mock(X509Source.class);
    SslContextFactory factory =
        SslFactory.createSslContextFactory(new SslConfig(config), mockSource);

    Assertions.assertEquals(SslContextFactory.Server.class, factory.getClass(),
        "Trust-only subclass should only be used when both ssl.spire.enabled and "
            + "ssl.spire.trust.only.enabled are true");
  }

  // Full-SPIRE + non-empty allowlist: the allowlist branch must build the SSLContext by hand
  // (key + trust managers wrapped in SpireSpiffeAllowlistTrustManager) without throwing, and
  // must NOT return the trust-only subclass.
  @Test
  public void testSpireAllowlistPathBuildsFactory() throws Exception {
    Map<String, String> rawConfig = new HashMap<>();
    rawConfig.put(RestConfig.SSL_KEYSTORE_LOCATION_CONFIG, asFile(asString(KEY, CERTCHAIN)));
    rawConfig.put(RestConfig.SSL_KEYSTORE_TYPE_CONFIG, PEM_TYPE);
    rawConfig.put(RestConfig.SSL_SPIRE_ENABLED_CONFIG, "true");
    rawConfig.put(RestConfig.SSL_SPIRE_TRUST_ONLY_ENABLED_CONFIG, "false");
    rawConfig.put(RestConfig.SSL_SPIRE_ACCEPTED_SPIFFE_ID_PATTERNS_CONFIG,
        ".*/service-a/.*");
    setConfigs(rawConfig);

    X509Source mockSource = Mockito.mock(X509Source.class);
    SslContextFactory factory =
        SslFactory.createSslContextFactory(new SslConfig(config), mockSource, null, null);

    Assertions.assertNotNull(factory);
    Assertions.assertEquals(SslContextFactory.Server.class, factory.getClass(),
        "allowlist path mutates the base Server (not the trust-only subclass)");
    Assertions.assertNotNull(factory.getSslContext(),
        "the allowlist path must set an SSLContext built from the wrapped trust manager");
  }

  // SPIRE with server-cert fallback: the keystore still provides the server certificate, and
  // only the trust manager is replaced.
  @ParameterizedTest(name = "x509Source present={0}")
  @CsvSource({"true", "false"})
  public void testSpireServersideValidationInstallsFallbackTrustManager(boolean withSource)
      throws Exception {
    setConfigs(spireServersideValidationConfig());

    X509Source source = withSource ? Mockito.mock(X509Source.class) : null;
    SslContextFactory factory =
        SslFactory.createSslContextFactory(new SslConfig(config), source, null, null);

    Assertions.assertNotNull(factory.getKeyStore());
    Assertions.assertEquals(getKeyStoreType(), factory.getKeyStore().getType());
    Assertions.assertNotEquals(SslContextFactory.Server.class, factory.getClass(),
        "SPIRE server-side validation should return an SslContextFactory.Server subclass");
    Assertions.assertNotNull(installedTrustManager(factory, null));
  }

  @Test
  public void testSpireServersideValidationAllowsRequiredClientAuth() throws Exception {
    Map<String, String> rawConfig = spireServersideValidationConfig();
    rawConfig.put(RestConfig.SSL_CLIENT_AUTHENTICATION_CONFIG,
        RestConfig.SSL_CLIENT_AUTHENTICATION_REQUIRED);
    setConfigs(rawConfig);

    Assertions.assertDoesNotThrow(() -> SslFactory.createSslContextFactory(
        new SslConfig(config), Mockito.mock(X509Source.class), null, null));
  }

  @Test
  public void testSpireServersideValidationRejectsTrustOnly() throws Exception {
    Map<String, String> rawConfig = spireServersideValidationConfig();
    rawConfig.put(RestConfig.SSL_SPIRE_TRUST_ONLY_ENABLED_CONFIG, "true");
    setConfigs(rawConfig);

    Assertions.assertThrows(ConfigException.class, () -> SslFactory.createSslContextFactory(
        new SslConfig(config), Mockito.mock(X509Source.class), null, null));
  }

  // The sub-mode is only read on a SPIRE-enabled listener.
  @Test
  public void testSpireServersideValidationIgnoredWithoutSpireEnabled() throws Exception {
    Map<String, String> rawConfig = spireServersideValidationConfig();
    rawConfig.put(RestConfig.SSL_SPIRE_ENABLED_CONFIG, "false");
    setConfigs(rawConfig);

    SslContextFactory factory = SslFactory.createSslContextFactory(
        new SslConfig(config), Mockito.mock(X509Source.class), null, null);

    Assertions.assertEquals(SslContextFactory.Server.class, factory.getClass());
  }

  @Test
  public void testSpireServersideValidationRequiresKeystore() throws Exception {
    Map<String, String> rawConfig = spireServersideValidationConfig();
    rawConfig.remove(RestConfig.SSL_KEYSTORE_LOCATION_CONFIG);
    rawConfig.remove(RestConfig.SSL_KEYSTORE_TYPE_CONFIG);
    setConfigs(rawConfig);

    Assertions.assertThrows(ConfigException.class, () -> SslFactory.createSslContextFactory(
        new SslConfig(config), Mockito.mock(X509Source.class), null, null));
  }

  @Test
  public void testServerCertFallbackRequiresSanSuffixes() throws Exception {
    Map<String, String> rawConfig = spireServersideValidationConfig();
    rawConfig.remove(RestConfig.SSL_MTLS_SERVER_CERT_SAN_SUFFIXES_CONFIG);
    setConfigs(rawConfig);

    Assertions.assertThrows(ConfigException.class, () -> SslFactory.createSslContextFactory(
        new SslConfig(config), Mockito.mock(X509Source.class), null, null));
  }

  @Test
  public void testServerCertFallbackDisabledDoesNotRequireSanSuffixes() throws Exception {
    Map<String, String> rawConfig = spireServersideValidationConfig();
    rawConfig.remove(RestConfig.SSL_MTLS_SERVER_CERT_SAN_SUFFIXES_CONFIG);
    rawConfig.put(
        RestConfig.SSL_MTLS_USE_SERVER_CERT_FOR_CLIENT_AUTH_SERVERSIDE_ENABLED_CONFIG, "false");
    setConfigs(rawConfig);

    Assertions.assertDoesNotThrow(() -> SslFactory.createSslContextFactory(
        new SslConfig(config), Mockito.mock(X509Source.class), null, null));
  }

  @Test
  public void testServerCertFallbackRejectsInvalidRevokedCertificateIds() throws Exception {
    Map<String, String> rawConfig = spireServersideValidationConfig();
    rawConfig.put(RestConfig.SSL_SECURITY_REVOKED_CERTIFICATE_IDS_CONFIG,
        "[{\"issuer\":\"CN=R3\",\"serialNumbers\":[\"ab\"]}]");
    setConfigs(rawConfig);

    Assertions.assertThrows(ConfigException.class, () -> SslFactory.createSslContextFactory(
        new SslConfig(config), Mockito.mock(X509Source.class), null, null));
  }

  // Without ssl.truststore.location, Jetty passes the keystore as the truststore. The fallback
  // must still use the JVM default truststore.
  @Test
  public void testServerCertFallbackUsesJvmDefaultTruststoreWhenNoneConfigured()
      throws Exception {
    Map<String, String> rawConfig = spireServersideValidationConfig();
    rawConfig.put(RestConfig.SSL_MTLS_ADVERTISED_ISSUER_PATTERNS_CONFIG, "="); // every CA
    setConfigs(rawConfig);
    SslContextFactory factory =
        SslFactory.createSslContextFactory(new SslConfig(config), null, null, null);

    X509Certificate[] issuers =
        installedTrustManager(factory, factory.getKeyStore()).getAcceptedIssuers();

    Assertions.assertTrue(Arrays.stream(issuers)
            .anyMatch(c -> c.getSubjectX500Principal().getName().contains("ISRG Root X1")),
        "expected the JVM default CAs, not the keystore");
  }

  @Test
  public void testServerCertFallbackUsesConfiguredTruststore() throws Exception {
    Map<String, String> rawConfig = spireServersideValidationConfig();
    rawConfig.put(RestConfig.SSL_MTLS_ADVERTISED_ISSUER_PATTERNS_CONFIG, "="); // every CA
    rawConfig.put(RestConfig.SSL_TRUSTSTORE_LOCATION_CONFIG, asFile(asString(CA1)));
    rawConfig.put(RestConfig.SSL_TRUSTSTORE_TYPE_CONFIG, PEM_TYPE);
    setConfigs(rawConfig);
    SslContextFactory factory =
        SslFactory.createSslContextFactory(new SslConfig(config), null, null, null);

    X509Certificate[] issuers =
        installedTrustManager(factory, factory.getTrustStore()).getAcceptedIssuers();

    Assertions.assertEquals(1, issuers.length, "expected only the configured truststore's CA");
  }

  private static SpireWithServerCertFallbackTrustManager installedTrustManager(
      SslContextFactory factory, KeyStore trustStoreFromJetty) throws Exception {
    Method getTrustManagers = SslContextFactory.class.getDeclaredMethod(
        "getTrustManagers", KeyStore.class, Collection.class);
    getTrustManagers.setAccessible(true);
    TrustManager[] tms =
        (TrustManager[]) getTrustManagers.invoke(factory, trustStoreFromJetty, null);
    Assertions.assertEquals(1, tms.length);
    Assertions.assertTrue(tms[0] instanceof SpireWithServerCertFallbackTrustManager,
        "Expected SpireWithServerCertFallbackTrustManager, got: " + tms[0].getClass().getName());
    return (SpireWithServerCertFallbackTrustManager) tms[0];
  }

  private Map<String, String> spireServersideValidationConfig() throws Exception {
    Map<String, String> rawConfig = new HashMap<>();
    rawConfig.put(RestConfig.SSL_KEYSTORE_LOCATION_CONFIG, asFile(asString(KEY, CERTCHAIN)));
    rawConfig.put(RestConfig.SSL_KEYSTORE_TYPE_CONFIG, PEM_TYPE);
    rawConfig.put(RestConfig.SSL_CLIENT_AUTHENTICATION_CONFIG,
        RestConfig.SSL_CLIENT_AUTHENTICATION_REQUESTED);
    rawConfig.put(RestConfig.SSL_SPIRE_ENABLED_CONFIG, "true");
    rawConfig.put(RestConfig.SSL_SPIRE_SERVERSIDE_VALIDATION_ENABLED_CONFIG, "true");
    rawConfig.put(
        RestConfig.SSL_MTLS_USE_SERVER_CERT_FOR_CLIENT_AUTH_SERVERSIDE_ENABLED_CONFIG, "true");
    rawConfig.put(RestConfig.SSL_MTLS_SERVER_CERT_SAN_SUFFIXES_CONFIG,
        ".confluent.cloud,.cpdev.cloud");
    rawConfig.put(RestConfig.SSL_MTLS_ADVERTISED_ISSUER_PATTERNS_CONFIG,
        "ISRG,Internet Security Research Group");
    return rawConfig;
  }

  @Test
  @SuppressWarnings("unchecked")
  public void testCompilePatternsSkipsNullAndBlankEntries() throws Exception {
    Method compile = SslFactory.class.getDeclaredMethod("compilePatterns", List.class);
    compile.setAccessible(true);

    Assertions.assertTrue(((List<Pattern>) compile.invoke(null, (List<String>) null)).isEmpty(),
        "null input -> empty");
    Assertions.assertTrue(((List<Pattern>) compile.invoke(null, Collections.emptyList())).isEmpty(),
        "empty input -> empty");

    List<Pattern> compiled =
        (List<Pattern>) compile.invoke(null, Arrays.asList("a.*", "", null, "b.*"));
    Assertions.assertEquals(2, compiled.size(), "null/blank entries are skipped");
    Assertions.assertTrue(compiled.get(0).matcher("abc").matches());
    Assertions.assertTrue(compiled.get(1).matcher("bcd").matches());
  }

  private String asString(String... pems) {
    StringBuilder builder = new StringBuilder();
    for (String pem : pems) {
      builder.append(pem);
      builder.append("\n");
    }
    return builder.toString().trim();
  }

  private String asFile(String pem) throws Exception {
    return TestUtils.tempFile(pem).getAbsolutePath();
  }

  private void verifyKeyStore(KeyStore ks, Password keyPassword) throws Exception {
    List<String> aliases = Collections.list(ks.aliases());
    Assertions.assertEquals(Collections.singletonList("kafka"), aliases);
    Assertions.assertNotNull(ks.getCertificate("kafka"), "Certificate not loaded");
    Assertions.assertNotNull(ks.getKey("kafka", keyPassword == null ? null : keyPassword.value().toCharArray()),
        "Private key not loaded");
    Assertions.assertEquals(getKeyStoreType(), ks.getType());
  }
}
