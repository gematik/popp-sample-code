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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.gematik.refpopp.popp_server.scenario.common.provider.StepId;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class ElcSessionContextTest {
  @Test
  void pendingResponsesUseCounterContentsForEqualityHashingAndStringRepresentation()
      throws ReflectiveOperationException {
    final var constructor =
        Class.forName(ElcSessionContext.class.getName() + "$PendingResponse")
            .getDeclaredConstructor(StepId.class, byte[].class);
    constructor.setAccessible(true);
    final var counter = new byte[16];
    counter[15] = 2;
    final var first = constructor.newInstance(StepId.SELECT_DF_ESIGN, counter);
    final var equivalent = constructor.newInstance(StepId.SELECT_DF_ESIGN, counter.clone());
    final var differentStep =
        constructor.newInstance(StepId.READ_EF_C_CH_AUT_E256, counter.clone());
    final var differentCounter = constructor.newInstance(StepId.SELECT_DF_ESIGN, new byte[16]);

    assertThat(equivalent).isEqualTo(first);
    assertThat(first)
        .isEqualTo(equivalent)
        .hasSameHashCodeAs(equivalent)
        .hasToString(
            "PendingResponse[stepId="
                + StepId.SELECT_DF_ESIGN
                + ", counter=[0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2]]")
        .isNotEqualTo(differentStep)
        .isNotEqualTo(differentCounter)
        .isNotEqualTo(null)
        .isNotEqualTo(new Object());
  }

  @Test
  void copiesInputsAndReturnsIndependentKeyCopies() {
    final var publicKey = new byte[65];
    final var encryptionKey = new byte[16];
    final var macKey = new byte[16];
    publicKey[0] = 4;
    encryptionKey[0] = 1;
    macKey[0] = 2;
    try (final var context =
        new ElcSessionContext("transport::request", publicKey, encryptionKey, macKey)) {
      publicKey[0] = 0;
      encryptionKey[0] = 0;
      macKey[0] = 0;
      assertThat(context.serverEphemeralPublicKey()[0]).isEqualTo((byte) 4);
      assertThat(context.encryptionKey()[0]).isEqualTo((byte) 1);
      assertThat(context.macKey()[0]).isEqualTo((byte) 2);
      context.encryptionKey()[0] = 3;
      context.macKey()[0] = 3;
      context.serverEphemeralPublicKey()[0] = 3;
      context.sendSequenceCounter()[0] = 3;
      assertThat(context.encryptionKey()[0]).isEqualTo((byte) 1);
      assertThat(context.macKey()[0]).isEqualTo((byte) 2);
      assertThat(context.serverEphemeralPublicKey()[0]).isEqualTo((byte) 4);
      assertThat(context.sendSequenceCounter()).containsOnly((byte) 0);
    }
  }

  @Test
  void closeErasesOwnedBuffersIsIdempotentAndRejectsFurtherKeyAccess() {
    final var context =
        new ElcSessionContext("transport::request", new byte[65], new byte[] {1}, new byte[] {2});
    final var buffers =
        Stream.of("serverEphemeralPublicKey", "encryptionKey", "macKey", "sendSequenceCounter")
            .map(name -> (byte[]) ReflectionTestUtils.getField(context, name))
            .toList();
    context.close();
    context.close();
    buffers.forEach(buffer -> assertThat(buffer).containsOnly((byte) 0));
    assertThatThrownBy(context::encryptionKey).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(context::macKey).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(context::serverEphemeralPublicKey).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(context::sendSequenceCounter).isInstanceOf(IllegalStateException.class);
  }
}
