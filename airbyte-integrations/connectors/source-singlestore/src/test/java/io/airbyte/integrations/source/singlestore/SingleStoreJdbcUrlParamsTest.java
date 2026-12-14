/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.source.singlestore;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.airbyte.commons.exceptions.ConfigErrorException;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class SingleStoreJdbcUrlParamsTest {

  static Stream<String> restrictedProperties() {
    return Stream.of("keyStore", "trustStore", "serverSslCert", "allowLocalInfile", "pipe", "localSocket",
        "socketFactory", "tlsSocketType", "credentialType", "consoleLogFilepath", "clientCertificateKeyStoreUrl")
        .flatMap(name -> Stream.of(name, name.toLowerCase(Locale.ROOT), name.toUpperCase(Locale.ROOT)));
  }

  @ParameterizedTest
  @MethodSource("restrictedProperties")
  void rejectsRestrictedPropertiesBeforeUsingTheirValues(String name) {
    for (String parameter : new String[] {name, name + "=", name + "=value-must-not-appear",
      "connectTimeout=1000&" + name + "=value-must-not-appear"}) {
      ConfigErrorException error = assertThrows(ConfigErrorException.class,
          () -> SingleStoreJdbcUrlParams.rejectRestrictedJdbcUrlParams(parameter));
      assertEquals("The JDBC parameter '" + name + "' is not supported. Remove it from the connection configuration.", error.getMessage());
      assertNull(error.getCause());
    }
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"connectTimeout=1000", "socketTimeout=1000&useServerPrepStmts=true", "sessionVariables=sql_mode=ANSI",
    "unknownDriverProperty=value", "clientCertificateKeyStorePassword=value", "keyStoreType=PKCS12", " keyStore=value", "key%53tore=value"})
  void acceptsOtherParameters(String parameters) {
    assertDoesNotThrow(() -> SingleStoreJdbcUrlParams.rejectRestrictedJdbcUrlParams(parameters));
  }

}
