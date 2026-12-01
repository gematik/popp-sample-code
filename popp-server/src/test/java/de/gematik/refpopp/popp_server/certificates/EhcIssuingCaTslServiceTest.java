/*
 * Copyright (Date see Readme), gematik GmbH
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * *******
 *
 * For additional notes and disclaimer from gematik and in case of changes by gematik find details in the "Readme" file.
 */

package de.gematik.refpopp.popp_server.certificates;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import de.gematik.pki.gemlibpki.commons.tsl.TslConstants;
import de.gematik.refpopp.popp_server.certificates.EhcTslTestFixture.Service;
import java.io.IOException;
import java.io.InputStream;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

class EhcIssuingCaTslServiceTest {

  private static final String LOCATION = "classpath:tsl.xml";
  private static final Duration REFRESH_INTERVAL = Duration.ofHours(24);

  private static X509CertificateParser parser;
  private static X509Certificate ca51;
  private static X509Certificate ca57;

  private EhcTslTestFixture fixture;
  private AtomicReference<Resource> tsl;
  private MutableClock clock;
  private EhcIssuingCaTslService sut;

  @BeforeAll
  static void loadCertificates() {
    parser = new X509CertificateParser();
    ca51 = parser.parse(new ClassPathResource("certificates/root/GEM.EGK-CA51_TEST-ONLY.der"));
    ca57 = parser.parse(new ClassPathResource("certificates/root/GEM.EGK-CA57_TEST-ONLY.pem"));
  }

  @BeforeEach
  void setUp() throws Exception {
    fixture = new EhcTslTestFixture();
    tsl = new AtomicReference<>();
    clock = new MutableClock(Instant.now());
    sut = service(LOCATION);
  }

  @Test
  void providesTheEgkIssuingCasOfTheSignedTsl() throws Exception {
    publish(1, days(10), Service.egkCa(ca51), Service.egkCa(ca57));

    sut.initialize();

    assertThat(sut.getEhcIssuingCas()).containsExactlyInAnyOrder(ca51, ca57);
  }

  @Test
  void ignoresEntriesThatAreNotInAccordanceEGkIssuingCas() throws Exception {
    publish(
        1,
        days(10),
        Service.egkCa(ca51),
        Service.egkCa(ca57).withStatus(TslConstants.SVCSTATUS_REVOKED),
        Service.egkCa(fixture.anchor()).withoutEgkAutOid(),
        Service.egkCa(ca57).withType(TslConstants.STI_OCSP),
        Service.egkCa(ca57).withStart(clock.instant().plusSeconds(3600)));

    sut.initialize();

    assertThat(sut.getEhcIssuingCas()).containsExactly(ca51);
  }

  @Test
  void providesOnlyTheOcspSignersThatAreInAccordance() throws Exception {
    publish(
        1,
        days(10),
        Service.egkCa(ca51),
        Service.ocspSigner(ca57),
        Service.ocspSigner(ca51).withStatus(TslConstants.SVCSTATUS_REVOKED),
        Service.ocspSigner(fixture.anchor()).withStart(clock.instant().plusSeconds(3600)));

    sut.initialize();

    assertThat(sut.getOcspServices())
        .extracting(service -> service.getFirstX509Certificate().getSubjectX500Principal())
        .containsExactly(ca57.getSubjectX500Principal());
    assertThat(sut.getEhcIssuingCas()).containsExactly(ca51);
  }

  @Test
  void providesNoOcspSignersWithoutAValidTsl() {
    tsl.set(unreadable());

    sut.initialize();

    assertThatThrownBy(sut::getOcspServices).isInstanceOf(CertificateException.class);
  }

  @Test
  void failsClosedWhenTheTslIsSignedByAnUntrustedSigner() throws Exception {
    tsl.set(
        new ByteArrayResource(
            fixture.signedByUnrelatedSigner(1, days(10), List.of(Service.egkCa(ca51)))));

    sut.initialize();

    assertThatThrownBy(sut::getEhcIssuingCas)
        .isInstanceOf(CertificateException.class)
        .hasMessage("No valid eGK TSL is available");
  }

  @Test
  void failsClosedWhenTheTslIsAlreadyExpired() {
    publish(1, Instant.now().minusSeconds(60), Service.egkCa(ca51));

    sut.initialize();

    assertThatThrownBy(sut::getEhcIssuingCas).isInstanceOf(CertificateException.class);
  }

  @Test
  void failsClosedWhenNoTslCanBeLoaded() {
    tsl.set(unreadable());

    assertThatCode(sut::initialize).doesNotThrowAnyException();
    assertThatThrownBy(sut::getEhcIssuingCas).isInstanceOf(CertificateException.class);
  }

  @Test
  void stopsProvidingCasWhenTheLoadedTslExpires() throws Exception {
    publish(1, days(2), Service.egkCa(ca51));
    sut.initialize();
    assertThat(sut.getEhcIssuingCas()).containsExactly(ca51);

    clock.advance(Duration.ofDays(3));

    assertThatThrownBy(sut::getEhcIssuingCas).isInstanceOf(CertificateException.class);
  }

  @Test
  void keepsThePreviousTslWhenARefreshFails() throws Exception {
    publish(1, days(10), Service.egkCa(ca51));
    sut.initialize();

    tsl.set(unreadable());
    sut.refresh();

    assertThat(sut.getEhcIssuingCas()).containsExactly(ca51);
  }

  @Test
  void keepsThePreviousTslWhenARefreshIsInvalid() throws Exception {
    publish(1, days(10), Service.egkCa(ca51));
    sut.initialize();

    tsl.set(
        new ByteArrayResource(
            fixture.signedByUnrelatedSigner(2, days(10), List.of(Service.egkCa(ca57)))));
    sut.refresh();

    assertThat(sut.getEhcIssuingCas()).containsExactly(ca51);
  }

  @Test
  void rejectsAnOlderTslThanTheLoadedOne() throws Exception {
    publish(5, days(10), Service.egkCa(ca51));
    sut.initialize();

    publish(4, days(10), Service.egkCa(ca57));
    sut.refresh();

    assertThat(sut.getEhcIssuingCas()).containsExactly(ca51);
  }

  @Test
  void switchesToANewerTsl() throws Exception {
    publish(1, days(10), Service.egkCa(ca51));
    sut.initialize();

    publish(2, days(10), Service.egkCa(ca57));
    sut.refresh();

    assertThat(sut.getEhcIssuingCas()).containsExactly(ca57);
  }

  @Test
  void refreshesOnlyOncePerRefreshInterval() throws Exception {
    publish(1, days(10), Service.egkCa(ca51));
    sut.initialize();
    publish(2, days(10), Service.egkCa(ca57));

    clock.advance(REFRESH_INTERVAL.minusMinutes(1));
    sut.refreshIfDue();
    assertThat(sut.getEhcIssuingCas()).containsExactly(ca51);

    clock.advance(Duration.ofMinutes(1));
    sut.refreshIfDue();
    assertThat(sut.getEhcIssuingCas()).containsExactly(ca57);
  }

  @Test
  void retriesAFailedRefreshWithoutWaitingForTheNextInterval() throws Exception {
    tsl.set(unreadable());
    sut.initialize();
    publish(1, days(10), Service.egkCa(ca51));

    sut.refreshIfDue();

    assertThat(sut.getEhcIssuingCas()).containsExactly(ca51);
  }

  @Test
  void rejectsUnencryptedAndMissingLocations() throws Exception {
    final var unencrypted = service("http://tsl.example.invalid/tsl.xml");
    final var blank = service(" ");

    assertThatThrownBy(unencrypted::initialize).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(blank::initialize).isInstanceOf(IllegalStateException.class);
  }

  private EhcIssuingCaTslService service(final String location) throws Exception {
    final var loader = mock(ResourceLoader.class);
    when(loader.getResource(LOCATION)).thenAnswer(invocation -> tsl.get());
    return new EhcIssuingCaTslService(
        location,
        new ByteArrayResource(fixture.anchor().getEncoded()),
        REFRESH_INTERVAL,
        parser,
        loader,
        clock);
  }

  private void publish(final long sequence, final Instant nextUpdate, final Service... services) {
    tsl.set(new ByteArrayResource(fixture.signedTsl(sequence, nextUpdate, List.of(services))));
  }

  private Instant days(final long days) {
    return clock.instant().plus(Duration.ofDays(days));
  }

  private static Resource unreadable() {
    return new AbstractResource() {
      @Override
      public String getDescription() {
        return "unreadable";
      }

      @Override
      public InputStream getInputStream() throws IOException {
        throw new IOException("TSL is not reachable");
      }
    };
  }

  private static final class MutableClock extends Clock {
    private Instant now;

    private MutableClock(final Instant now) {
      this.now = now;
    }

    private void advance(final Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(final ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
