package com.techpulse.starter.security.internal;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.UUID;

final class InternalSecurityTestKeys {

  private final RSAKey rsaKey;

  InternalSecurityTestKeys() {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      KeyPair pair = generator.generateKeyPair();
      this.rsaKey =
          new RSAKey.Builder((RSAPublicKey) pair.getPublic())
              .privateKey((RSAPrivateKey) pair.getPrivate())
              .keyID(UUID.randomUUID().toString())
              .build();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  RSAPrivateKey privateKey() {
    try {
      return rsaKey.toRSAPrivateKey();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  String privateKeyPem() {
    String encoded =
        Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(privateKey().getEncoded());
    return "-----BEGIN PRIVATE KEY-----\n" + encoded + "\n-----END PRIVATE KEY-----";
  }

  String jwks() {
    return new JWKSet(rsaKey.toPublicJWK()).toString();
  }
}
