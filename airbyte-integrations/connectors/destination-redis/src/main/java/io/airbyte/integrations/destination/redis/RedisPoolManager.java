/*
 * Copyright (c) 2026 Airbyte, Inc., all rights reserved.
 */

package io.airbyte.integrations.destination.redis;

import com.fasterxml.jackson.databind.JsonNode;
import io.airbyte.commons.exceptions.ConfigErrorException;
import javax.net.ssl.SSLSocketFactory;
import redis.clients.jedis.Jedis;

class RedisPoolManager {

  private static final String PARAM_HOST = "host";
  private static final String PARAM_PORT = "port";
  private static final String PARAM_USERNAME = "username";
  private static final String PARAM_PASSWORD = "password";
  private static final String PARAM_SSL_MODE = "ssl_mode";
  private static final int CONNECTION_TIMEOUT = 10000;

  static Jedis initConnection(JsonNode jsonConfig) {
    Jedis jedis = null;
    final String host = jsonConfig.get(PARAM_HOST).asText();
    final int port = jsonConfig.get(PARAM_PORT).asInt(6379);
    final String username = jsonConfig.has(PARAM_USERNAME) ? jsonConfig.get(PARAM_USERNAME).asText() : "";
    final String password = jsonConfig.has(PARAM_PASSWORD) ? jsonConfig.get(PARAM_PASSWORD).asText() : "";
    try {
      if (RedisSslUtil.isSsl(jsonConfig)) {
        // Without a socket factory, Jedis uses the default one of the JVM.
        final SSLSocketFactory sslSocketFactory = RedisSslUtil.createSslSocketFactory(jsonConfig.get(PARAM_SSL_MODE)).orElse(null);
        jedis = new Jedis(host, port, CONNECTION_TIMEOUT, true, sslSocketFactory, null, null);
      } else {
        jedis = new Jedis(host, port, CONNECTION_TIMEOUT, false);
      }
      jedis.auth(username, password);
      return jedis;
    } catch (ConfigErrorException e) {
      throw e;
    } catch (Exception e) {
      if (jedis != null) {
        jedis.close();
      }
      throw new RuntimeException(e);
    }
  }

}
