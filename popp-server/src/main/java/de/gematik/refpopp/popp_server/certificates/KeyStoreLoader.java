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

import de.gematik.poppcommons.api.enums.BdeErrorCode;
import de.gematik.poppcommons.api.exceptions.KeyStoreException;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Locale;
import org.springframework.core.io.Resource;

/**
 * Loads a Java keystore from a Spring resource.
 *
 * <p>The loader opens the configured resource with its password and converts loading failures to a
 * {@link KeyStoreException} with the server-internal-error code.
 */
public class KeyStoreLoader {
  private final Resource truststoreLocation;
  private final String truststorePassword;

  public KeyStoreLoader(final Resource truststoreLocation, final String truststorePassword) {
    this.truststoreLocation = truststoreLocation;
    this.truststorePassword = truststorePassword;
  }

  public KeyStore load() throws KeyStoreException {
    try (final var is = truststoreLocation.getInputStream()) {
      final var type = KeyStore.getDefaultType();
      // gemLibPki prioritizes BC, whose JKS support cannot load private-key entries.
      final var truststore =
          switch (type.toLowerCase(Locale.ROOT)) {
            case "jks", "pkcs12" -> KeyStore.getInstance(type, "SUN");
            default -> KeyStore.getInstance(type);
          };
      truststore.load(is, truststorePassword.toCharArray());
      return truststore;
    } catch (final GeneralSecurityException | IOException e) {
      throw new KeyStoreException(
          "Could not load key store " + e.getMessage(), BdeErrorCode.SERVICE_INTERNAL_SERVER_ERROR);
    }
  }
}
