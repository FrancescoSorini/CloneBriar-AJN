package org.briarproject.bramble.plugin.bluetooth.ajndiscovery;

import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.crypto.PrivateKey;
import org.briarproject.bramble.api.crypto.PublicKey;
import org.briarproject.bramble.api.system.Clock;
import org.briarproject.bramble.api.identity.AJN_Role;
import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import javax.inject.Inject;
import javax.inject.Singleton;

import static java.util.logging.Level.WARNING;
import static java.util.logging.Logger.getLogger;

/**
 * Gestisce la creazione e la verifica delle attestazioni di appartenenza e ruolo alla rete AJN.
 */
@Singleton
@MethodsNotNullByDefault
@ParametersNotNullByDefault
public class AJN_RoleProofManager {

	private static final Logger LOG = getLogger(AJN_RoleProofManager.class.getName());

	private static final String PROOF_LABEL = "org.briarproject.ajn.ROLE_PROOF_SIGNATURE";
	private static final long MAX_CLOCK_SKEW_MS = TimeUnit.MINUTES.toMillis(10);

	/**
	 *
	 * Classe per formattare la prova che un telefono invia all'altro
	 * */
	public static class RoleProof {
		private final AJN_Role role;
		private final long timestamp;
		private final byte[] signature;
		private final byte[] rawPublicKey;

		public RoleProof(AJN_Role role, long timestamp, byte[] signature, byte[] rawPublicKey) {
			this.role = role;
			this.timestamp = timestamp;
			this.signature = signature;
			this.rawPublicKey = rawPublicKey;
		}

		public AJN_Role getRole() {
			return role;
		}

		public long getTimestamp() {
			return timestamp;
		}

		public byte[] getSignature() {
			return signature;
		}

		public byte[] getRawPublicKey() {
			return rawPublicKey;
		}
	}

	private final CryptoComponent crypto;
	private final Clock clock;

	@Inject
	public AJN_RoleProofManager(CryptoComponent crypto, Clock clock) {
		this.crypto = crypto;
		this.clock = clock;
	}

	/**
	 * Crea un'attestazione di ruolo firmata digitalmente con la chiave d'identità del nodo.
	 *
	 * @param role          Il ruolo dichiarato dal nodo (SANDBOX o TRUSTED).
	 * @param sessionNonce  Il nonce inviato dall'altro dispositivo per prevenire replay attacks.
	 * @param privateKey    La chiave privata dell'autore locale.
	 * @param rawPublicKey  I byte della chiave pubblica corrispondente dell'autore.
	 * @return Oggetto RoleProof contenente il ruolo, il timestamp e la firma digitale.
	 */
	public RoleProof createRoleProof(AJN_Role role, byte[] sessionNonce, PrivateKey privateKey, byte[] rawPublicKey)
			throws GeneralSecurityException {

		long now = clock.currentTimeMillis();
		byte[] toSign = buildSignedPayload(role, sessionNonce, now);
		byte[] signature = crypto.sign(PROOF_LABEL, toSign, privateKey);

		return new RoleProof(role, now, signature, rawPublicKey);
	}

	/**
	 * Verifica la validità di una prova di ruolo ricevuta da un altro dispositivo.
	 *
	 * @param proof              La prova di ruolo ricevuta dal nodo remoto.
	 * @param expectedNonce      Il nonce di sessione che abbiamo inviato al nodo remoto.
	 * @return true se la firma è valida ed il timestamp rientra nella tolleranza di 10 minuti.
	 */
	public boolean verifyRoleProof(RoleProof proof, byte[] expectedNonce) {
		long now = clock.currentTimeMillis();

		// 1. Controllo Replay Attack: Verifico il timestamp del mittente (tolleranza 10 min)
		if (Math.abs(now - proof.getTimestamp()) > MAX_CLOCK_SKEW_MS) {
			LOG.warning("Prova AJN rifiutata: timestamp scaduto o non valido. Delta: " + (now - proof.getTimestamp()) + " ms");
			return false;
		}

		try {
			// 2. Ricostruisco il payload originale signed
			byte[] expectedSignedPayload = buildSignedPayload(proof.getRole(), expectedNonce, proof.getTimestamp());

			// 3. Estraggo la chiave pubblica dal parser di Briar
			PublicKey publicKey = crypto.getSignatureKeyParser().parsePublicKey(proof.getRawPublicKey());

			// 4. Verifico la firma crittografica Ed25519
			return crypto.verifySignature(proof.getSignature(), PROOF_LABEL, expectedSignedPayload, publicKey);

		} catch (GeneralSecurityException e) {
			LOG.log(WARNING, "Errore durante la verifica della firma della prova AJN", e);
			return false;
		}
	}

	private byte[] buildSignedPayload(AJN_Role role, byte[] sessionNonce, long timestamp) {
		byte[] roleBytes = role.name().getBytes();
		ByteBuffer buffer = ByteBuffer.allocate(sessionNonce.length + roleBytes.length + 8);
		buffer.put(sessionNonce);
		buffer.put(roleBytes);
		buffer.putLong(timestamp);
		return buffer.array();
	}
}