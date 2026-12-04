package org.briarproject.bramble.crypto;

import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.crypto.SecretKey;
import org.briarproject.bramble.api.system.Clock;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_EphemeralTokenGenerator;
import org.briarproject.bramble.test.BrambleTestCase;
import org.briarproject.bramble.test.TestSecureRandomProvider;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AJN_EphemeralTokenGeneratorTest extends BrambleTestCase {

	private static final long BLOCK = 600_000L;
	private final CryptoComponent crypto =
			new CryptoComponentImpl(new TestSecureRandomProvider(), null);
	private final MutableClock clock = new MutableClock();
	private final AJN_EphemeralTokenGenerator generator =
			new AJN_EphemeralTokenGenerator(crypto, clock);
	private final SecretKey key = new SecretKey(new byte[SecretKey.LENGTH]);

	// Verifica il MAC troncato e la stabilita del token nello stesso blocco.
	@Test
	public void testTokenFormatAndRotation() {
		clock.now = 10 * BLOCK;
		byte[] token = generator.generateCurrentToken(key);
		byte[] input = ByteBuffer.allocate(8).putLong(10).array();
		byte[] mac = crypto.mac("org.briarproject.ajn.EPHEMERAL_TOKEN", key,
				input);
		assertEquals(7, token.length);
		assertArrayEquals(Arrays.copyOf(mac, 7), token);
		clock.now += BLOCK - 1;
		assertArrayEquals(token, generator.generateCurrentToken(key));
		clock.now++;
		assertFalse(Arrays.equals(token, generator.generateCurrentToken(key)));
	}

	// Verifica la tolleranza di un blocco e il rifiuto oltre la finestra.
	@Test
	public void testValidationWindow() {
		clock.now = 10 * BLOCK;
		byte[] token = generator.generateCurrentToken(key);
		for (int offset = -2; offset <= 2; offset++) {
			clock.now = (10 + offset) * BLOCK;
			assertEquals(Math.abs(offset) <= 1,
					generator.isValidToken(token, key));
		}
	}

	// Verifica il rifiuto di token alterati, di lunghezza errata o con altra chiave.
	@Test
	public void testRejectsInvalidTokensAndKeys() {
		clock.now = 10 * BLOCK;
		byte[] token = generator.generateCurrentToken(key);
		assertTrue(generator.isValidToken(token, key));
		byte[] differentKey = new byte[SecretKey.LENGTH];
		differentKey[0] = 1;
		assertFalse(generator.isValidToken(token, new SecretKey(differentKey)));
		assertFalse(generator.isValidToken(Arrays.copyOf(token, 6), key));
		assertFalse(generator.isValidToken(Arrays.copyOf(token, 8), key));
		token[0] ^= 1;
		assertFalse(generator.isValidToken(token, key));
	}

	private static class MutableClock implements Clock {
		private long now;

		@Override
		public long currentTimeMillis() {
			return now;
		}

		@Override
		public void sleep(long milliseconds) {
			now += milliseconds;
		}
	}
}
