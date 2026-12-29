package de.hsh.favs.sharewise.expense;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import de.hsh.favs.sharewise.expense.shared.UserId;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * Signs real RSA JWTs in tests so the entire Spring Security resource-server chain runs
 * without starting a Keycloak container (conventions 02).
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestTokens {

	private static final KeyPair KEYS = generateKeyPair();

	private static final KeyPair OTHER_KEYS = generateKeyPair();

	@Bean
	@Primary
	JwtDecoder testJwtDecoder() {
		return NimbusJwtDecoder.withPublicKey((RSAPublicKey) KEYS.getPublic()).build();
	}

	public static String bearer(UserId userId) {
		return "Bearer " + sign(userId.value().toString(), KEYS);
	}

	public static String bearerWithSubject(String subject) {
		return "Bearer " + sign(subject, KEYS);
	}

	public static String bearerSignedByWrongKey(UserId userId) {
		return "Bearer " + sign(userId.value().toString(), OTHER_KEYS);
	}

	private static String sign(String subject, KeyPair keys) {
		try {
			JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer("http://test-issuer/realms/sharewise")
				.issueTime(Date.from(Instant.now()))
				.expirationTime(Date.from(Instant.now().plusSeconds(300)));
			if (subject != null) {
				claims.subject(subject);
			}
			SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
			jwt.sign(new RSASSASigner((RSAPrivateKey) keys.getPrivate()));
			return jwt.serialize();
		}
		catch (JOSEException e) {
			throw new IllegalStateException("Failed to sign test JWT", e);
		}
	}

	private static KeyPair generateKeyPair() {
		try {
			KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
			gen.initialize(2048);
			return gen.generateKeyPair();
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
