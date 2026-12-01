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

import de.gematik.openhealth.asn1.Asn1TagClass;
import de.gematik.openhealth.asn1.Asn1TagForm;
import de.gematik.openhealth.asn1.Openhealth_asn1Kt;
import de.gematik.openhealth.crypto.Openhealth_cryptoKt;
import de.gematik.refpopp.popp_server.scenario.common.provider.ScenarioId;
import de.gematik.refpopp.popp_server.scenario.common.provider.StepId;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResult;
import de.gematik.refpopp.popp_server.scenario.common.result.ScenarioResult.ScenarioResultStep;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public final class SecureMessagingTestSupport {
  public static final String SELECT = "00a4040c0aa000000167455349474e";
  public static final String READ = "00b08400000000";
  static final byte[] ENC = HexFormat.of().parseHex("000102030405060708090a0b0c0d0e0f");
  static final byte[] MAC = HexFormat.of().parseHex("101112131415161718191a1b1c1d1e1f");

  private SecureMessagingTestSupport() {}

  public static ElcSessionContext context(final String sessionId) {
    return new ElcSessionContext(sessionId, new byte[65], ENC, MAC);
  }

  public static void prepare(final ElcSessionContext context) {
    context.protectCommand(StepId.SELECT_DF_ESIGN, SELECT);
    context.protectCommand(StepId.READ_EF_C_CH_AUT_E256, READ);
  }

  public static ScenarioResult exchange(
      final byte[] aut, final String status, final boolean encrypted) throws Exception {
    return new ScenarioResult(
        ScenarioId.READ_X509,
        List.of(
            new ScenarioResultStep(StepId.MUTUAL_AUTHENTICATION_STEP_2, "9000", new byte[0]),
            new ScenarioResultStep(
                StepId.SELECT_DF_ESIGN, "9000", response(2, new byte[0], "9000", false)),
            new ScenarioResultStep(
                StepId.READ_EF_C_CH_AUT_E256, status, response(4, aut, status, encrypted))));
  }

  static byte[] response(
      final int counter, final byte[] data, final String status, final boolean encrypted)
      throws Exception {
    final var dataObject =
        data.length == 0
            ? new byte[0]
            : encrypted
                ? object(0x87, join(new byte[] {1}, encrypt(counter, pad(data))))
                : object(0x81, data);
    return signedBody(counter, join(dataObject, object(0x99, HexFormat.of().parseHex(status))));
  }

  static byte[] signedBody(final int counter, final byte[] objects) throws Exception {
    return signedBody(MAC, counter, objects);
  }

  static byte[] signedBody(final byte[] macKey, final int counter, final byte[] objects)
      throws Exception {
    final var ssc = new byte[16];
    ssc[15] = (byte) counter;
    return join(
        objects, object(0x8e, Openhealth_cryptoKt.aesCmac(macKey, join(ssc, pad(objects)), 8)));
  }

  static byte[] encrypt(final int counter, final byte[] padded) throws Exception {
    final var key = new SecretKeySpec(ENC, "AES");
    final var ssc = new byte[16];
    ssc[15] = (byte) counter;
    final var ecb = Cipher.getInstance("AES/ECB/NoPadding", "SunJCE");
    ecb.init(Cipher.ENCRYPT_MODE, key);
    final var cbc = Cipher.getInstance("AES/CBC/NoPadding", "SunJCE");
    cbc.init(Cipher.ENCRYPT_MODE, key, new IvParameterSpec(ecb.doFinal(ssc)));
    return cbc.doFinal(padded);
  }

  static byte[] object(final int tag, final byte[] value) throws Exception {
    return Openhealth_asn1Kt.writeTaggedObject(
        Asn1TagClass.CONTEXT_SPECIFIC, Asn1TagForm.PRIMITIVE, tag & 0x1f, value);
  }

  static byte[] pad(final byte[] value) {
    final var result = Arrays.copyOf(value, ((value.length + 16) / 16) * 16);
    result[value.length] = (byte) 0x80;
    return result;
  }

  static byte[] join(final byte[]... values) {
    final int length = Arrays.stream(values).mapToInt(value -> value.length).sum();
    final var result = new byte[length];
    int offset = 0;
    for (final var value : values) {
      System.arraycopy(value, 0, result, offset, value.length);
      offset += value.length;
    }
    return result;
  }
}
