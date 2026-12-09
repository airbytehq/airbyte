/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.mongodb;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mongodb.ConnectionString;
import io.airbyte.commons.exceptions.ConfigErrorException;
import io.airbyte.commons.json.Jsons;
import io.airbyte.protocol.models.v0.AirbyteConnectionStatus;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class MongodbConnectionValuesTest {

  private final MongodbDestination destination = new MongodbDestination();

  private static ObjectNode standalone(final String host, final Object port) {
    return config(Map.of("instance", "standalone", "host", host, "port", port, "tls", true));
  }

  private static ObjectNode replica(final String serverAddresses, final String replicaSet) {
    return config(Map.of("instance", "replica", "server_addresses", serverAddresses, "replica_set", replicaSet));
  }

  private static ObjectNode atlas(final String clusterUrl) {
    return config(Map.of("instance", "atlas", "cluster_url", clusterUrl));
  }

  private static ObjectNode legacy(final String host, final String port) {
    return (ObjectNode) Jsons.jsonNode(Map.of(
        "host", host,
        "port", port,
        "database", "dbName",
        "auth_type", Map.of("authorization", "login/password", "username", "user", "password", "pass")));
  }

  private static ObjectNode config(final Map<String, Object> instanceType) {
    return (ObjectNode) Jsons.jsonNode(Map.of(
        "instance_type", instanceType,
        "database", "dbName",
        "auth_type", Map.of("authorization", "login/password", "username", "user", "password", "pass")));
  }

  private static ObjectNode withDatabase(final String database) {
    return standalone("localhost", 27017).put("database", database);
  }

  private static ObjectNode withCredentials(final String username, final String password) {
    final ObjectNode config = standalone("localhost", 27017);
    ((ObjectNode) config.get("auth_type")).put("username", username).put("password", password);
    return config;
  }

  private ConnectionString parsed(final JsonNode config) {
    return new ConnectionString(destination.getConnectionString(config));
  }

  private void assertRejected(final JsonNode config, final String expectedMessage, final String rejectedValue) {
    final ConfigErrorException exception = assertThrows(ConfigErrorException.class, () -> destination.getConnectionString(config));
    assertEquals(expectedMessage, exception.getMessage());
    assertFalse(exception.getMessage().contains(rejectedValue));
    assertNull(exception.getCause());
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "localhost", "mongo.example.com", "My-Host.Example.COM", "my_host", "10.0.0.5", "[::1]", "[2001:db8::1]", "[fe80::1%en0]", "[fe80::1%1]",
    "[::ffff:10.0.0.5]", "möngo.example.com"
  })
  void hostNamesAndAddressesAreAccepted(final String host) {
    final ConnectionString connectionString = parsed(standalone(host, 27017));

    assertEquals(List.of(host + ":27017"), connectionString.getHosts());
    assertEquals(Boolean.TRUE, connectionString.getSslEnabled());
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "localhost:27017/dbName?ssl=false&x=", "localhost/admin", "localhost?tls=false", "localhost#x", "user@localhost", "localhost&tls=false",
    "localhost;tls=false", "localhost%2Fadmin", "fe80::1%en0", "[fe80::1%en0/admin]", "[fe80::1%en0?tls=false]", "[localhost/admin]", "local=host",
    "local\\host", "local'host", "local\"host"
  })
  void hostWithACharacterOutsideAHostNameIsRejected(final String host) {
    assertRejected(standalone(host, 27017), MongodbConnectionValues.INVALID_HOST_MESSAGE, host);
    assertRejected(legacy(host, "27017"), MongodbConnectionValues.INVALID_HOST_MESSAGE, host);
  }

  @ParameterizedTest
  @ValueSource(strings = {"27017/dbName?ssl=false&x=", "27017?tls=false", "27017,other:27017", "-1", "abc", "27 017", ""})
  void portThatIsNotANumberIsRejected(final String port) {
    assertRejected(standalone("localhost", port), MongodbConnectionValues.INVALID_PORT_MESSAGE, port.isEmpty() ? "27017" : port);
    assertRejected(legacy("localhost", port), MongodbConnectionValues.INVALID_PORT_MESSAGE, port.isEmpty() ? "27017" : port);
  }

  @Test
  void portIsAcceptedAsANumberAndAsText() {
    assertEquals(List.of("localhost:27017"), parsed(standalone("localhost", 27017)).getHosts());
    assertEquals(List.of("localhost:27018"), parsed(standalone("localhost", "27018")).getHosts());
    assertEquals(List.of("localhost:27019"), parsed(legacy("localhost", "27019")).getHosts());
  }

  private static Stream<Arguments> acceptedServerAddresses() {
    return Stream.of(
        arguments("host1:27017,host2:27017,host3:27017", List.of("host1:27017", "host2:27017", "host3:27017")),
        arguments("host1,host2", List.of("host1", "host2")),
        arguments("host1:27017", List.of("host1:27017")),
        arguments("host1:27017,host2:27017,", List.of("host1:27017", "host2:27017")),
        arguments("[::1]:27017,10.0.0.5:27018", List.of("10.0.0.5:27018", "[::1]:27017")));
  }

  @ParameterizedTest
  @MethodSource("acceptedServerAddresses")
  void serverAddressListsAreAccepted(final String serverAddresses, final List<String> expectedHosts) {
    final ConnectionString connectionString = parsed(replica(serverAddresses, "rs0"));

    assertEquals(expectedHosts.stream().sorted().toList(), connectionString.getHosts().stream().sorted().toList());
    assertEquals("rs0", connectionString.getRequiredReplicaSetName());
    assertEquals(Boolean.TRUE, connectionString.getSslEnabled());
  }

  @Test
  void serverAddressListWithSpacesAfterTheCommasIsAccepted() {
    assertDoesNotThrow(() -> parsed(replica("host1:27017, host2:27017", "rs0")));
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "host1:27017/dbName?ssl=false&x=", "host1:27017,host2:27017/admin", "host1:27017?tls=false", "user:pass@host1:27017", "host1:27017&tls=false",
    "host1:27017;host2:27017", "host1:27017#x", "%2Ftmp%2Fmongodb-27017.sock"
  })
  void serverAddressesWithACharacterOutsideAHostListAreRejected(final String serverAddresses) {
    assertRejected(replica(serverAddresses, "rs0"), MongodbConnectionValues.INVALID_SERVER_ADDRESSES_MESSAGE, serverAddresses);
  }

  @Test
  void clusterHostNameIsAccepted() {
    final ConnectionString connectionString = new ConnectionString(destination.getConnectionString(atlas("cluster0.ab1cd.mongodb.net"))
        .replace("mongodb+srv://", "mongodb://"));

    assertEquals(List.of("cluster0.ab1cd.mongodb.net"), connectionString.getHosts());
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "cluster0.ab1cd.mongodb.net/dbName?tls=false&x=", "mongodb+srv://cluster0.ab1cd.mongodb.net", "cluster0.ab1cd.mongodb.net/",
    "cluster0.ab1cd.mongodb.net?tls=false", "user@cluster0.ab1cd.mongodb.net", "cluster0.ab1cd.mongodb.net&tls=false"
  })
  void clusterUrlThatIsNotAHostNameIsRejected(final String clusterUrl) {
    assertRejected(atlas(clusterUrl), MongodbConnectionValues.INVALID_CLUSTER_URL_MESSAGE, clusterUrl);
  }

  @ParameterizedTest
  @ValueSource(strings = {"rs0", "replicaName", "replica-set_1.prod", "rs/0", "rs 0", "rs#0", "rs@0", "rs?0", "réplica"})
  void replicaSetNamesAreAcceptedAndLeaveTheOtherOptionsUnchanged(final String replicaSet) {
    final ConnectionString connectionString = parsed(replica("host1:27017,host2:27017", replicaSet));

    assertEquals(replicaSet, connectionString.getRequiredReplicaSetName());
    assertEquals(Boolean.TRUE, connectionString.getSslEnabled());
    assertNull(connectionString.getSslInvalidHostnameAllowed());
    assertEquals(Boolean.FALSE, connectionString.isDirectConnection());
    assertNull(connectionString.getCredential().getAuthenticationMechanism());
    assertEquals("admin", connectionString.getCredential().getSource());
  }

  @ParameterizedTest
  @ValueSource(strings = {
    "rs0&ssl=false", "rs0&tlsAllowInvalidHostnames=true", "rs0&authMechanism=PLAIN&authSource=$external", "rs0;ssl=false", "&ssl=false", "rs0&"
  })
  void replicaSetNameThatStartsAnotherOptionIsRejected(final String replicaSet) {
    assertRejected(replica("host1:27017,host2:27017", replicaSet), MongodbConnectionValues.INVALID_REPLICA_SET_MESSAGE, replicaSet);
  }

  @ParameterizedTest
  @ValueSource(strings = {"dbName", "db-name_1", "a&b", "a#b", "a@b", "a;b", "a=b", "données"})
  void databaseNamesAreAcceptedAndLeaveTheOptionsUnchanged(final String database) {
    final ConnectionString connectionString = parsed(withDatabase(database));

    assertEquals(database, connectionString.getDatabase());
    assertEquals(List.of("localhost:27017"), connectionString.getHosts());
    assertEquals(Boolean.TRUE, connectionString.getSslEnabled());
    assertEquals("admin", connectionString.getCredential().getSource());
  }

  @ParameterizedTest
  @ValueSource(strings = {"dbName?ssl=false&x=", "dbName?authMechanism=PLAIN", "a/b", "dbName/", "a b", "dbName\t", "dbName\n"})
  void databaseNameThatEndsThePathIsRejected(final String database) {
    assertRejected(withDatabase(database), MongodbConnectionValues.INVALID_DATABASE_MESSAGE, database);
  }

  private static Stream<Arguments> acceptedCredentials() {
    return Stream.of(
        arguments("user", "pass", "user", "pass"),
        arguments("user", "p?a#s&s=1;2", "user", "p?a#s&s=1;2"),
        arguments("user", "p+a ss", "user", "p+a ss"),
        arguments("user", "pässwörd", "user", "pässwörd"),
        arguments("user", "", "user", ""),
        // A percent-encoded value is decoded by the driver, as before.
        arguments("me%40example.com", "p%40ss%3Aword%2F1", "me@example.com", "p@ss:word/1"));
  }

  @ParameterizedTest
  @MethodSource("acceptedCredentials")
  void credentialsAreAcceptedAndReachTheDriverUnchanged(final String username,
                                                        final String password,
                                                        final String expectedUsername,
                                                        final String expectedPassword) {
    final ConnectionString connectionString = parsed(withCredentials(username, password));

    assertEquals(expectedUsername, connectionString.getUsername());
    assertEquals(expectedPassword, new String(connectionString.getPassword()));
    assertEquals(List.of("localhost:27017"), connectionString.getHosts());
    assertEquals(Boolean.TRUE, connectionString.getSslEnabled());
    assertEquals("admin", connectionString.getCredential().getSource());
  }

  @ParameterizedTest
  @ValueSource(strings = {"pa/ss", "x@other:27017/dbName?ssl=false&y=", "pass/"})
  void credentialThatEndsTheCredentialsPartIsRejected(final String value) {
    assertRejected(withCredentials("user", value), MongodbConnectionValues.INVALID_CREDENTIALS_MESSAGE, value);
    assertRejected(withCredentials(value, "pass"), MongodbConnectionValues.INVALID_CREDENTIALS_MESSAGE, value);
  }

  @Test
  void credentialsThatTheNoneAuthorizationDoesNotUseAreNotChecked() {
    final ObjectNode config = standalone("localhost", 27017);
    config.set("auth_type", Jsons.jsonNode(Map.of("authorization", "none", "username", "old/user", "password", "old/password")));

    final ConnectionString connectionString = parsed(config);

    assertNull(connectionString.getCredential());
    assertEquals(List.of("localhost:27017"), connectionString.getHosts());
  }

  @Test
  void fieldsOfAnInstanceTypeThatIsNotSelectedAreNotChecked() {
    final ObjectNode standalone = standalone("localhost", 27017);
    ((ObjectNode) standalone.get("instance_type")).put("replica_set", "unused&name").put("server_addresses", "unused/addresses")
        .put("cluster_url", "unused/cluster");
    final ObjectNode replica = replica("host1:27017,host2:27017", "rs0");
    ((ObjectNode) replica.get("instance_type")).put("host", "unused/host").put("port", "unused").put("cluster_url", "unused/cluster");
    final ObjectNode atlas = atlas("cluster0.ab1cd.mongodb.net");
    ((ObjectNode) atlas.get("instance_type")).put("host", "unused/host").put("port", "unused").put("replica_set", "unused&name")
        .put("server_addresses", "unused/addresses");

    assertEquals("mongodb://user:pass@localhost:27017/dbName?authSource=admin&ssl=true", destination.getConnectionString(standalone));
    assertEquals("mongodb://user:pass@host1:27017,host2:27017/dbName?authSource=admin&directConnection=false&ssl=true&replicaSet=rs0",
        destination.getConnectionString(replica));
    assertEquals("mongodb+srv://user:pass@cluster0.ab1cd.mongodb.net/dbName?retryWrites=true&w=majority&tls=true",
        destination.getConnectionString(atlas));
  }

  @Test
  void checkFailsWithTheFixedMessageBeforeItOpensAConnection() {
    final AirbyteConnectionStatus status = destination.check(replica("host1:27017,host2:27017", "rs0&ssl=false"));

    assertEquals(AirbyteConnectionStatus.Status.FAILED, status.getStatus());
    assertEquals(MongodbConnectionValues.INVALID_REPLICA_SET_MESSAGE, status.getMessage());
  }

  @Test
  void writeFailsWithAConfigErrorBeforeItOpensAConnection() {
    final JsonNode config = replica("host1:27017,host2:27017", "rs0&ssl=false");

    final ConfigErrorException exception = assertThrows(ConfigErrorException.class, () -> destination.getConsumer(config, null, message -> {}));
    assertEquals(MongodbConnectionValues.INVALID_REPLICA_SET_MESSAGE, exception.getMessage());
  }

  @Test
  void aValueThatIsNotInTheConfigurationIsNotChecked() {
    final ObjectNode config = replica("host1:27017,host2:27017", "rs0");
    ((ObjectNode) config.get("instance_type")).remove("replica_set");

    assertTrue(destination.getConnectionString(config).endsWith("ssl=true"));
  }

}
