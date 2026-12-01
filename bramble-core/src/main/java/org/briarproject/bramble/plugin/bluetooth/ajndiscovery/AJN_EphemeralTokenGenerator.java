package org.briarproject.bramble.plugin.bluetooth.ajndiscovery;

import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.crypto.SecretKey;
import org.briarproject.bramble.api.system.Clock;
import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import javax.inject.Singleton;

/**
 * Genera e valida token temporanei a 7 byte per l'annuncio BLE.
 * Protegge la privacy dell'utente ruotando i token ogni 10 minuti.
 */
@Singleton
@MethodsNotNullByDefault
@ParametersNotNullByDefault
public class AJN_EphemeralTokenGenerator {

	public static final int TOKEN_LENGTH_BYTES = 7;
	private static final long TIME_BLOCK_DURATION_MS = TimeUnit.MINUTES.toMillis(10);
	private static final String HMAC_LABEL = "org.briarproject.ajn.EPHEMERAL_TOKEN";

	private final CryptoComponent crypto;
	private final Clock clock;

	@Inject
	public AJN_EphemeralTokenGenerator(CryptoComponent crypto, Clock clock) {
		this.crypto = crypto;
		this.clock = clock;
	}

	/**
	 * Genera il token temporaneo per la finestra temporale corrente.
	 *
	 * @param localSecretKey La chiave segreta derivata dall'identità dell'utente.
	 * @return Array di 7 byte contenente il token ephemeral.
	 */
	public byte[] generateCurrentToken(SecretKey localSecretKey) {
		long currentBlock = getCurrentTimeBlock(clock.currentTimeMillis());
		return generateTokenForBlock(localSecretKey, currentBlock);
	}

	/**
	 * Verifica se un token ricevuto da un altro dispositivo corrisponde a quello atteso,
	 * considerando una finestra di tolleranza di ±1 blocco temporale (±10 min).
	 */
	public boolean isValidToken(byte[] receivedToken, SecretKey expectedSecretKey) {
		if (receivedToken.length != TOKEN_LENGTH_BYTES) return false;

		long currentBlock = getCurrentTimeBlock(clock.currentTimeMillis());

		// Controllo la finestra corrente, quella precedente e quella successiva
		for (long offset = -1; offset <= 1; offset++) {
			byte[] expectedToken = generateTokenForBlock(expectedSecretKey, currentBlock + offset);
			if (MessageDigest.isEqual(receivedToken, expectedToken)) {
				return true;
			}
		}
		return false;
	}

	private long getCurrentTimeBlock(long timeMillis) {
		return timeMillis / TIME_BLOCK_DURATION_MS;
	}

	private byte[] generateTokenForBlock(SecretKey secretKey, long timeBlock) {
		ByteBuffer buffer = ByteBuffer.allocate(8);
		buffer.putLong(timeBlock);

		// Calcola MAC HMAC-SHA256 e tronca ai primi 7 byte
		byte[] hmac = crypto.mac(HMAC_LABEL, secretKey, buffer.array());
		byte[] token = new byte[TOKEN_LENGTH_BYTES];
		System.arraycopy(hmac, 0, token, 0, TOKEN_LENGTH_BYTES);
		return token;
	}
}
