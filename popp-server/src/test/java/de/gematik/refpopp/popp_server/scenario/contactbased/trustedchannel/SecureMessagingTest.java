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

package de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel;

import static de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.SecureMessagingTestSupport.ENC;
import static de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.SecureMessagingTestSupport.MAC;
import static de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.SecureMessagingTestSupport.READ;
import static de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.SecureMessagingTestSupport.SELECT;
import static de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.SecureMessagingTestSupport.context;
import static de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.SecureMessagingTestSupport.encrypt;
import static de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.SecureMessagingTestSupport.exchange;
import static de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.SecureMessagingTestSupport.join;
import static de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.SecureMessagingTestSupport.object;
import static de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.SecureMessagingTestSupport.pad;
import static de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.SecureMessagingTestSupport.prepare;
import static de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.SecureMessagingTestSupport.response;
import static de.gematik.refpopp.popp_server.scenario.contactbased.trustedchannel.SecureMessagingTestSupport.signedBody;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.gematik.openhealth.crypto.Openhealth_cryptoKt;
import de.gematik.poppcommons.api.exceptions.ScenarioException;
import de.gematik.refpopp.popp_server.scenario.common.provider.StepId;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResult;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResult.ScenarioResultStep;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import javax.smartcardio.CommandAPDU;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

class SecureMessagingTest {
  private final ElcSessionContext context = context("transport::request");

  @AfterEach
  void tearDown() {
    context.close();
  }

  @Test
  void dataObjectsUseArrayContentsForEqualityHashingAndStringRepresentation()
      throws ReflectiveOperationException {
    final var constructor =
        Class.forName(SecureMessaging.class.getName() + "$DataObject")
            .getDeclaredConstructor(int.class, byte[].class, int.class);
    constructor.setAccessible(true);
    final var value = new byte[] {(byte) 0x90, 0};
    final var first = constructor.newInstance(0x99, value, 4);
    final var equivalent = constructor.newInstance(0x99, value.clone(), 4);
    final var differentTag = constructor.newInstance(0x81, value.clone(), 4);
    final var differentValue = constructor.newInstance(0x99, new byte[] {0x62, (byte) 0x81}, 4);
    final var differentEnd = constructor.newInstance(0x99, value.clone(), 5);

    assertThat(first)
        .isEqualTo(equivalent)
        .hasSameHashCodeAs(equivalent)
        .hasToString("DataObject[tag=153, value=[-112, 0], end=4]");
    assertThat(equivalent).isEqualTo(first);
    assertThat(first)
        .isNotEqualTo(differentTag)
        .isNotEqualTo(differentValue)
        .isNotEqualTo(differentEnd)
        .isNotEqualTo(null)
        .isNotEqualTo(new Object());
  }

  @Test
  void commandsHaveIndependentCmacReferenceValuesAndReserveResponseCounters() throws Exception {
    final var select =
        new CommandAPDU(
            HexFormat.of().parseHex(context.protectCommand(StepId.SELECT_DF_ESIGN, SELECT)));
    final var read =
        new CommandAPDU(
            HexFormat.of().parseHex(context.protectCommand(StepId.READ_EF_C_CH_AUT_E256, READ)));
    final var ssc = new byte[16];
    ssc[15] = 1;
    final var selectData =
        object(
            0x87,
            join(new byte[] {1}, encrypt(1, pad(HexFormat.of().parseHex("a000000167455349474e")))));
    final var selectMac =
        Openhealth_cryptoKt.aesCmac(
            MAC, join(ssc, pad(HexFormat.of().parseHex("0ca4040c")), pad(selectData)), 8);
    assertThat(select.getBytes())
        .isEqualTo(
            join(
                HexFormat.of().parseHex("0ca4040c1d"),
                selectData,
                object(0x8e, selectMac),
                new byte[] {0}));
    ssc[15] = 3;
    final var readMac =
        Openhealth_cryptoKt.aesCmac(
            MAC,
            join(
                ssc,
                pad(HexFormat.of().parseHex("0cb08400")),
                pad(HexFormat.of().parseHex("97020000"))),
            8);
    assertThat(read.getBytes())
        .isEqualTo(
            join(
                HexFormat.of().parseHex("0cb0840000000e970200008e08"), readMac, new byte[] {0, 0}));
    assertThat(context.sendSequenceCounter()[15]).isEqualTo((byte) 4);
    assertThat(select.getNe()).isEqualTo(256);
    assertThat(read.getNe()).isEqualTo(65536);
  }

  @ParameterizedTest
  @CsvSource({"false,9000", "true,9000", "false,6281", "true,6281"})
  void authenticatesPlaintextAndEncryptedResponseDataAndPreservesCertificateBytes(
      final boolean encrypted, final String status) throws Exception {
    final var aut = new byte[900];
    for (int i = 0; i < aut.length; i++) {
      aut[i] = (byte) i;
    }
    prepare(context);
    final var result = context.authenticateReadX509(exchange(aut, status, encrypted));
    assertThat(result.scenarioResultSteps().get(2).data()).isEqualTo(aut);
    assertThat(result.scenarioResultSteps().get(2).statusWord()).isEqualTo(status);
    assertThatThrownBy(context::macKey).isInstanceOf(IllegalStateException.class);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 15, 16, 17, 127, 128, 255, 256, 511})
  void handlesIsoPaddingAndTlvLengthBoundaries(final int length) throws Exception {
    prepare(context);
    final var data = new byte[length];
    Arrays.fill(data, (byte) 0x80);
    assertThat(
            context
                .authenticateReadX509(exchange(data, "9000", true))
                .scenarioResultSteps()
                .get(2)
                .data())
        .isEqualTo(data);
  }

  @Test
  void rejectsEverySingleByteModificationOfEitherProtectedResponse() throws Exception {
    final var original = exchange(new byte[] {1, 2, 3}, "9000", true);
    for (int step = 1; step <= 2; step++) {
      final var data = original.scenarioResultSteps().get(step).data();
      for (int i = 0; i < data.length; i++) {
        try (final var candidate = context("transport::candidate")) {
          prepare(candidate);
          final var tampered = data.clone();
          tampered[i] ^= 1;
          final var changed = replace(original, step, "9000", tampered);
          assertThatThrownBy(() -> candidate.authenticateReadX509(changed))
              .as("step %s byte %s", step, i)
              .isInstanceOf(ScenarioException.class);
          assertThatThrownBy(candidate::encryptionKey).isInstanceOf(IllegalStateException.class);
        }
      }
    }
  }

  @ParameterizedTest
  @MethodSource("malformedBodies")
  void rejectsMalformedMissingDuplicateAndUnexpectedObjectsEvenWithAValidMac(final String body)
      throws Exception {
    prepare(context);
    final var original = exchange(new byte[] {1}, "9000", false);
    final var malformed = signedBody(4, HexFormat.of().parseHex(body));
    final var scenarioResult = replace(original, 2, "9000", malformed);
    assertThatThrownBy(() -> context.authenticateReadX509(scenarioResult))
        .isInstanceOf(ScenarioException.class);
  }

  static Stream<String> malformedBodies() {
    return Stream.of(
        "",
        "990190",
        "9902900099029000",
        "81010181010299029000",
        "81010187010199029000",
        "800199029000",
        "810099029000",
        "818001000099029000",
        "8181010199029000",
        "818201000199029000",
        "9982029000",
        "8e08000000000000000099029000");
  }

  @Test
  void rejectsValidMacWithInvalidEncryptedPadding() throws Exception {
    prepare(context);
    final var original = exchange(new byte[] {1}, "9000", true);
    final var malformed =
        signedBody(
            4,
            join(
                object(0x87, join(new byte[] {1}, encrypt(4, new byte[16]))),
                object(0x99, HexFormat.of().parseHex("9000"))));
    final var scenarioResult = replace(original, 2, "9000", malformed);
    assertThatThrownBy(() -> context.authenticateReadX509(scenarioResult))
        .isInstanceOf(ScenarioException.class)
        .hasRootCauseMessage("Invalid secure-messaging ISO padding");
  }

  @Test
  void rejectsMissingMacTrailingBytesAndAuthenticatedUnexpectedStatus() throws Exception {
    final var original = exchange(new byte[] {1}, "9000", false);
    final var read = original.scenarioResultSteps().get(2).data();
    final var invalidBodies =
        List.of(
            Arrays.copyOf(read, read.length - 10),
            join(read, new byte[] {0}),
            join(read, object(0x8e, new byte[8])));
    for (final var body : invalidBodies) {
      try (final var candidate = context("transport::invalid")) {
        prepare(candidate);
        final var scenarioResult = replace(original, 2, "9000", body);
        assertThatThrownBy(() -> candidate.authenticateReadX509(scenarioResult))
            .isInstanceOf(ScenarioException.class);
      }
    }
    prepare(context);
    final var badStatus = response(4, new byte[] {1}, "6a80", false);
    final var unexpectedStatusResult = replace(original, 2, "6a80", badStatus);
    assertThatThrownBy(() -> context.authenticateReadX509(unexpectedStatusResult))
        .isInstanceOf(ScenarioException.class);
  }

  @Test
  void doesNotAcceptAnExtraGa2SignatureFieldOrAnUnauthenticatedSelect() throws Exception {
    final var original = exchange(new byte[] {1}, "9000", false);
    prepare(context);
    final var extraGa2Data = replace(original, 0, "9000", new byte[] {1});
    assertThatThrownBy(() -> context.authenticateReadX509(extraGa2Data))
        .isInstanceOf(ScenarioException.class);
    try (final var plainSelect = context("transport::plain-select")) {
      prepare(plainSelect);
      final var unauthenticatedSelect = replace(original, 1, "9000", new byte[0]);
      assertThatThrownBy(() -> plainSelect.authenticateReadX509(unauthenticatedSelect))
          .isInstanceOf(ScenarioException.class);
    }
  }

  @Test
  void rejectsPlaintextDowngradeAndMismatchingOuterStatus() throws Exception {
    prepare(context);
    final var original = exchange(new byte[] {1}, "6281", false);
    final var mismatchingStatusResult =
        replace(original, 2, "9000", original.scenarioResultSteps().get(2).data());
    assertThatThrownBy(() -> context.authenticateReadX509(mismatchingStatusResult))
        .isInstanceOf(ScenarioException.class);
    try (final var plain = context("transport::plain")) {
      prepare(plain);
      final var plaintextResult = replace(original, 2, "9000", new byte[] {1});
      assertThatThrownBy(() -> plain.authenticateReadX509(plaintextResult))
          .isInstanceOf(ScenarioException.class);
    }
  }

  @Test
  void rejectsReorderedResponsesAndResponsesFromAnotherSession() throws Exception {
    prepare(context);
    final var original = exchange(new byte[] {1}, "9000", false);
    final var reordered =
        replace(original, 1, "9000", original.scenarioResultSteps().get(2).data());
    assertThatThrownBy(() -> context.authenticateReadX509(reordered))
        .isInstanceOf(ScenarioException.class);
    final var otherMac = MAC.clone();
    otherMac[0] ^= 1;
    try (final var other = new ElcSessionContext("other::request", new byte[65], ENC, otherMac)) {
      prepare(other);
      assertThatThrownBy(() -> other.authenticateReadX509(original))
          .isInstanceOf(ScenarioException.class);
    }
  }

  @Test
  void rejectsReplayAndUnpreparedOrRepeatedCommands() throws Exception {
    final var unpreparedResult = exchange(new byte[] {1}, "9000", false);
    assertThatThrownBy(() -> context.authenticateReadX509(unpreparedResult))
        .isInstanceOf(ScenarioException.class);
    try (final var duplicate = context("transport::duplicate")) {
      duplicate.protectCommand(StepId.SELECT_DF_ESIGN, SELECT);
      assertThatThrownBy(() -> duplicate.protectCommand(StepId.SELECT_DF_ESIGN, SELECT))
          .isInstanceOf(ScenarioException.class);
    }
    try (final var used = context("transport::used")) {
      prepare(used);
      final var responses = exchange(new byte[] {1}, "9000", false);
      used.authenticateReadX509(responses);
      assertThatThrownBy(() -> used.authenticateReadX509(responses))
          .isInstanceOf(ScenarioException.class);
    }
  }

  @Test
  void counterOverflowAbortsAndErasesKeysInsteadOfWrapping() {
    final var counter = (byte[]) ReflectionTestUtils.getField(context, "sendSequenceCounter");
    Arrays.fill(counter, (byte) 0xff);
    assertThatThrownBy(() -> context.protectCommand(StepId.SELECT_DF_ESIGN, SELECT))
        .isInstanceOf(ScenarioException.class);
    assertThatThrownBy(context::encryptionKey).isInstanceOf(IllegalStateException.class);
  }

  static ScenarioResult replace(
      final ScenarioResult original, final int index, final String status, final byte[] data) {
    final var steps = new java.util.ArrayList<>(original.scenarioResultSteps());
    steps.set(index, new ScenarioResultStep(steps.get(index).name(), status, data));
    return new ScenarioResult(original.name(), List.copyOf(steps));
  }
}
